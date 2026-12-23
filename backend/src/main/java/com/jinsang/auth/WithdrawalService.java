package com.jinsang.auth;

import com.jinsang.recording.OriginalAudioStorage;
import com.jinsang.recording.RecordFailure;
import com.jinsang.work.RecordJobLease;
import java.time.Duration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class WithdrawalService {
    private final AppUserRepository users;
    private final PasswordHasher hasher;
    private final JdbcTemplate db;
    private final RecordJobLease leases;

    WithdrawalService(AppUserRepository users, PasswordHasher hasher, JdbcTemplate db, RecordJobLease leases) {
        this.users = users;
        this.hasher = hasher;
        this.db = db;
        this.leases = leases;
    }

    private record Job(long id, String status) {}

    @Transactional
    public void withdraw(AuthController.LoginSession login, String password, long signedInAt) {
        long id = login.memberId();
        // 업로드와 동일한 회원 → 기록 잠금 순서를 유지한다.
        var member = users.lockById(id).filter(AppUser::active)
                .filter(u -> login.passwordVersion().equals(PasswordHasher.version(u.passwordHash())))
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        if (member.email() == null && "!social-only".equals(member.passwordHash())) {
            if (System.currentTimeMillis() - signedInAt > Duration.ofMinutes(5).toMillis()) {
                throw new RecordFailure(403, "RECENT_LOGIN_REQUIRED");
            }
        } else if (password == null || password.length() > AuthService.LOGIN_PASSWORD_MAX
                || !hasher.matches(password, member.passwordHash())) {
            throw new RecordFailure(400, "WRONG_CURRENT_PASSWORD");
        }

        var jobs = db.query("""
                SELECT id, status FROM analysis_session WHERE owner_id=? ORDER BY id FOR UPDATE
                """, (row, index) -> new Job(row.getLong(1), row.getString(2)), id);
        for (var job : jobs) {
            if ("TRANSCRIBING".equals(job.status()) || "PROCESSING".equals(job.status())) {
                leases.recover(id, job.id());
            }
        }
        if (!db.queryForList("""
                SELECT id FROM analysis_session WHERE owner_id=?
                AND status IN ('TRANSCRIBING','PROCESSING') FOR UPDATE
                """, Long.class, id).isEmpty()) throw new RecordFailure(409, "RECORD_BUSY");

        String records = "SELECT id FROM analysis_session WHERE owner_id=?";
        String results = "SELECT id FROM analysis_result WHERE session_id IN (" + records + ")";
        String revisions = "SELECT id FROM transcript_revision WHERE session_id IN (" + records + ")";
        db.update("DELETE FROM chat_message WHERE result_id IN (" + results + ")", id);
        db.update("DELETE FROM analysis_evidence WHERE result_id IN (" + results + ")", id);
        db.update("DELETE FROM analysis_result WHERE session_id IN (" + records + ")", id);
        db.update("DELETE FROM utterance WHERE revision_id IN (" + revisions + ")", id);
        db.update("DELETE FROM transcript_revision WHERE session_id IN (" + records + ")", id);
        // V7 원본 BLOB과 V3·V4·V10의 연결 정보, 재설정 토큰, 업로드 키는 FK로 함께 삭제된다.
        OriginalAudioStorage.audioQueries(db).batchUpdate("DELETE FROM audio_asset WHERE session_id=?",
                jobs, 10, (ps, job) -> ps.setLong(1, job.id()));
        db.update("DELETE FROM analysis_session WHERE owner_id=?", id);
        db.update("DELETE FROM password_reset_token WHERE user_id=?", id);
        if (db.update("DELETE FROM app_user WHERE id=?", id) != 1) throw new RecordFailure(409, "AUTH_REQUIRED");
    }
}
