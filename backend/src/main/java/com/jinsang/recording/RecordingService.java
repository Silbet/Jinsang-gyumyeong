package com.jinsang.recording;

import com.jinsang.work.RecordJobLease;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class RecordingService {
    record Receipt(long recordId, String status, boolean created) {}
    private record Existing(long id, String fingerprint, String status) {}
    private final JdbcTemplate jdbc;
    private final RecordJobLease leases;

    RecordingService(JdbcTemplate jdbc, RecordJobLease leases) {
        this.jdbc = jdbc;
        this.leases = leases;
    }

    @Transactional
    public Receipt store(long owner, RecordingUpload upload) {
        // 회원 단위로만 최초 등록과 응답 유실 재시도를 직렬화한다.
        if (jdbc.queryForList("SELECT id FROM app_user WHERE id=? AND status='ACTIVE' FOR UPDATE",
                Long.class, owner).isEmpty()) {
            throw new RecordFailure(401, "AUTH_REQUIRED");
        }
        var previous = jdbc.query("""
                SELECT id, upload_fingerprint, status FROM analysis_session
                WHERE owner_id=? AND upload_request_key=? FOR UPDATE
                """, (rs, n) -> new Existing(rs.getLong(1), rs.getString(2), rs.getString(3)), owner, upload.key());
        if (!previous.isEmpty()) {
            var same = previous.get(0);
            if (!same.fingerprint().equals(upload.fingerprint())
                    || Set.of("DELETING", "RECEIVING").contains(same.status())) {
                throw new RecordFailure(409, "UPLOAD_CONFLICT");
            }
            return new Receipt(same.id(), same.status(), false);
        }
        var now = LocalDateTime.now(ZoneOffset.UTC);
        long record = insert("""
                INSERT INTO analysis_session
                  (owner_id, upload_request_key, upload_fingerprint, status, current_version, recorded_at, saved_at)
                VALUES (?, ?, ?, 'STORED', 0, ?, ?)
                """, owner, upload.key(), upload.fingerprint(), LocalDateTime.ofInstant(upload.started(), ZoneOffset.UTC), now);
        long asset = insert("""
                INSERT INTO audio_asset (session_id, storage_key, mime_type, size_bytes, status)
                VALUES (?, ?, ?, ?, 'ACTIVE')
                """, record, "database/audio/" + record, upload.mime(), upload.bytes().length);
        jdbc.update("INSERT INTO recorded_audio_blob (audio_asset_id, source_bytes, stt_consent_at) VALUES (?, ?, ?)",
                asset, upload.bytes(), now);
        return new Receipt(record, "STORED", true);
    }

    @Transactional
    public void delete(long owner, long id, boolean onlyAudio) {
        leases.recover(owner, id);
        String state = jdbc.queryForList("""
                SELECT status FROM analysis_session WHERE id=? AND owner_id=? AND saved_at IS NOT NULL
                  AND status NOT IN ('RECEIVING', 'DELETING') FOR UPDATE
                """, String.class, id, owner).stream().findFirst().orElseThrow(RecordFailure::missing);
        if ("TRANSCRIBING".equals(state) || "PROCESSING".equals(state)) {
            throw new RecordFailure(409, "RECORD_BUSY");
        }
        if (onlyAudio) {
            if (jdbc.queryForList("""
                    SELECT t.id FROM transcript_revision t JOIN analysis_session s ON s.id=t.session_id
                    WHERE s.id=? AND t.version_no=s.current_version AND t.mask_state='REVIEWED'
                      AND t.confirmed_at IS NOT NULL
                    """, Long.class, id).isEmpty()) {
                throw new RecordFailure(409, "REVIEW_REQUIRED");
            }
            if (jdbc.update("DELETE FROM audio_asset WHERE session_id=?", id) == 0) {
                throw new RecordFailure(404, "AUDIO_NOT_FOUND");
            }
            return;
        }
        // 외래 키의 역순으로 지운다. 원본 바이트는 V7의 FK로 같은 트랜잭션에서 삭제된다.
        jdbc.update("DELETE FROM chat_message WHERE result_id IN (SELECT id FROM analysis_result WHERE session_id=?)", id);
        jdbc.update("DELETE FROM analysis_evidence WHERE result_id IN (SELECT id FROM analysis_result WHERE session_id=?)", id);
        jdbc.update("DELETE FROM analysis_result WHERE session_id=?", id);
        jdbc.update("DELETE FROM utterance WHERE revision_id IN (SELECT id FROM transcript_revision WHERE session_id=?)", id);
        jdbc.update("DELETE FROM transcript_revision WHERE session_id=?", id);
        jdbc.update("DELETE FROM audio_asset WHERE session_id=?", id);
        jdbc.update("DELETE FROM analysis_session WHERE id=? AND owner_id=?", id, owner);
    }

    private long insert(String sql, Object... parameters) {
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < parameters.length; i++) statement.setObject(i + 1, parameters[i]);
            return statement;
        }, key);
        Number id = key.getKey();
        if (id == null) throw new IllegalStateException("Missing generated ID");
        return id.longValue();
    }
}
