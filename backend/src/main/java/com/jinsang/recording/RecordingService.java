package com.jinsang.recording;

import com.jinsang.work.RecordJobLease;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

@Service
class RecordingService {
    record Receipt(long recordId, String status, boolean created) {}
    private record Existing(long id, String fingerprint, String status) {}
    private final JdbcTemplate jdbc;
    private final JdbcTemplate audio;
    private final RecordJobLease leases;

    private final PrivateAudioObjects objects;
    private final TransactionTemplate tx;

    RecordingService(JdbcTemplate jdbc, RecordJobLease leases, PrivateAudioObjects objects, TransactionTemplate tx) {
        this.objects = objects;
        this.tx = tx;
        this.jdbc = jdbc;
        this.audio = OriginalAudioStorage.audioQueries(jdbc);
        this.leases = leases;
    }

    public Receipt store(long owner, RecordingUpload upload) {
        if (!objects.enabled()) return tx.execute(status -> save(owner, upload, null));
        String key = java.util.UUID.randomUUID().toString();
        Receipt existing = tx.execute(status -> {
            Receipt prior = previous(owner, upload);
            if (prior == null) objects.reserve(key, owner, upload.key());
            return prior;
        });
        if (existing != null) return existing;
        try {
            var staged = objects.stage(key, upload.bytes());
            return tx.execute(status -> save(owner, upload, staged));
        } catch (RuntimeException failure) {
            objects.release(key);
            throw failure;
        }
    }

    private Receipt previous(long owner, RecordingUpload upload) {
        lockOwner(owner);
        if (!jdbc.queryForList("""
                SELECT 1 FROM retired_upload_key
                WHERE owner_id=? AND key_digest=UNHEX(SHA2(CONCAT(?, ':', ?), 256)) FOR UPDATE
                """, Integer.class, owner, owner, upload.key()).isEmpty()) {
            throw new RecordFailure(409, "UPLOAD_RETIRED");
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
            leases.recover(owner, same.id());
            String state = jdbc.queryForObject("SELECT status FROM analysis_session WHERE id=? AND owner_id=? FOR UPDATE",
                    String.class, same.id(), owner);
            return new Receipt(same.id(), "LIMIT_REACHED".equals(state) ? "NEEDS_INFO" : state, false);
        }
        return null;
    }

    private Receipt save(long owner, RecordingUpload upload, PrivateAudioObjects.Staged staged) {
        Receipt prior = previous(owner, upload);
        if (prior != null) {
            if (staged != null) objects.release(staged.key());
            return prior;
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
                """, record, staged == null ? "database/audio/" + record : staged.key(), upload.mime(), upload.bytes().length);
        if (staged != null) {
            if (audio.update("""
                    UPDATE private_audio_object SET asset_id=?, reservation=NULL, retry_at=UTC_TIMESTAMP(3)
                    WHERE object_key=? AND asset_id IS NULL AND reservation IS NOT NULL AND attempts=0 AND retry_at>UTC_TIMESTAMP(3)
                    """, asset, staged.key()) != 1) throw new RecordFailure(503, "AUDIO_STORAGE_ERROR");
            audio.update("INSERT INTO recorded_audio_blob(audio_asset_id,object_sha256,stt_consent_at) VALUES (?,?,?)",
                    asset, staged.digest(), now);
        } else audio.update("INSERT INTO recorded_audio_blob (audio_asset_id, source_bytes, stt_consent_at) VALUES (?, ?, ?)",
                asset, upload.bytes(), now);
        return new Receipt(record, "STORED", true);
    }

    // 등록과 전체 삭제는 항상 회원 → 기록 순서로 잠근다.
    private void lockOwner(long owner) {
        if (jdbc.queryForList("SELECT id FROM app_user WHERE id=? AND status='ACTIVE' FOR UPDATE",
                Long.class, owner).isEmpty()) {
            throw new RecordFailure(401, "AUTH_REQUIRED");
        }
    }

    @Transactional
    public void delete(long owner, long id, boolean onlyAudio) {
        if (!onlyAudio) lockOwner(owner);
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
            if (audio.update("DELETE FROM audio_asset WHERE session_id=?", id) == 0) {
                throw new RecordFailure(404, "AUDIO_NOT_FOUND");
            }
            return;
        }
        jdbc.update("""
                INSERT INTO retired_upload_key (owner_id, key_digest)
                SELECT owner_id, UNHEX(SHA2(CONCAT(owner_id, ':', upload_request_key), 256))
                FROM analysis_session WHERE id=? AND owner_id=?
                """, id, owner);
        // 외래 키의 역순으로 지운다. 원본 바이트는 V7의 FK로 같은 트랜잭션에서 삭제된다.
        jdbc.update("DELETE FROM chat_message WHERE result_id IN (SELECT id FROM analysis_result WHERE session_id=?)", id);
        jdbc.update("DELETE FROM analysis_evidence WHERE result_id IN (SELECT id FROM analysis_result WHERE session_id=?)", id);
        jdbc.update("DELETE FROM analysis_result WHERE session_id=?", id);
        jdbc.update("DELETE FROM utterance WHERE revision_id IN (SELECT id FROM transcript_revision WHERE session_id=?)", id);
        jdbc.update("DELETE FROM transcript_revision WHERE session_id=?", id);
        audio.update("DELETE FROM audio_asset WHERE session_id=?", id);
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
