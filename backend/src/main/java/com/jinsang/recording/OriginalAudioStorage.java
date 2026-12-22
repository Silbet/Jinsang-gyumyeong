package com.jinsang.recording;

import com.jinsang.transcript.audio.StoredAudio;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class OriginalAudioStorage {
    private final JdbcTemplate jdbc;

    private final PrivateAudioObjects objects;

    PrivateAudioObjects.Staged stage(byte[] data) { return objects.stage(data); }

    public OriginalAudioStorage(JdbcTemplate jdbc, PrivateAudioObjects objects) {
        this.objects = objects;
        this.jdbc = audioQueries(jdbc);
    }

    // 같은 DataSource와 트랜잭션에 참여하고 일반 쿼리의 제한은 유지한다.
    public static JdbcTemplate audioQueries(JdbcTemplate shared) {
        var audio = new JdbcTemplate(java.util.Objects.requireNonNull(shared.getDataSource()));
        audio.setQueryTimeout(30);
        return audio;
    }

    private static final String AVAILABLE = """
             FROM analysis_session s
             JOIN app_user m ON m.id = s.owner_id AND m.status = 'ACTIVE'
             JOIN audio_asset a ON a.session_id = s.id AND a.status = 'ACTIVE'
             JOIN recorded_audio_blob b ON b.audio_asset_id = a.id AND b.stt_consent_at IS NOT NULL
             WHERE s.id = ? AND s.saved_at IS NOT NULL AND s.status NOT IN ('RECEIVING','DELETING')
            """;

    public Optional<StoredAudio> loadOriginalAudio(long recordId) {
        // 전사 서비스가 소유권을 검사하고 TRANSCRIBING을 선점한 뒤에만 읽는다.
        record Source(byte[] bytes, String mime, String key, String digest, long length) {}
        return jdbc.query("SELECT b.source_bytes,a.mime_type,a.storage_key,b.object_sha256,a.size_bytes "
                + AVAILABLE + " AND s.status='TRANSCRIBING'", (r, n) -> new Source(r.getBytes(1),
                        r.getString(2), r.getString(3), r.getString(4), r.getLong(5)), recordId)
                .stream().findFirst().map(source -> {
                    if (source.bytes != null) return new StoredAudio(source.bytes, source.mime);
                    byte[] data = objects.read(source.key, 0, source.length);
                    if (!PrivateAudioObjects.hash(data).equals(source.digest))
                        throw new RecordFailure(503, "AUDIO_STORAGE_ERROR");
                    return new StoredAudio(data, source.mime);
                });
    }

    record AudioInfo(long assetId, String contentType, long length, String key) {}

    AudioInfo forMember(long ownerId, long recordId) {
        return jdbc.query("SELECT a.id,a.mime_type,COALESCE(OCTET_LENGTH(b.source_bytes),a.size_bytes),"
                + "CASE WHEN b.source_bytes IS NULL THEN a.storage_key END " + AVAILABLE + " AND s.owner_id=?",
                (r, n) -> new AudioInfo(r.getLong(1), r.getString(2), r.getLong(3), r.getString(4)), recordId, ownerId)
                .stream().findFirst().orElseThrow(() -> new RecordFailure(404, "AUDIO_NOT_FOUND"));
    }

    byte[] read(long ownerId, long recordId, AudioInfo file, long start, long length) {
        if (file.key != null) {
            if (jdbc.queryForList("SELECT 1 " + AVAILABLE + " AND s.owner_id=? AND a.id=? AND a.storage_key=?",
                    Integer.class, recordId, ownerId, file.assetId, file.key).isEmpty())
                throw new RecordFailure(404, "AUDIO_NOT_FOUND");
            return objects.read(file.key, start, length);
        }
        return jdbc.query("SELECT SUBSTRING(b.source_bytes, ?, ?) " + AVAILABLE + " AND s.owner_id = ? AND a.id = ?",
                (row, n) -> row.getBytes(1), start + 1, length, recordId, ownerId, file.assetId())
                .stream().findFirst().orElseThrow(() -> new RecordFailure(404, "AUDIO_NOT_FOUND"));
    }
}
