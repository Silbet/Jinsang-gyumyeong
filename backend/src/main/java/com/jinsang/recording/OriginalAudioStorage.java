package com.jinsang.recording;

import com.jinsang.transcript.audio.StoredAudio;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class OriginalAudioStorage {
    private final JdbcTemplate jdbc;

    public OriginalAudioStorage(JdbcTemplate jdbc) {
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
        return jdbc.query("SELECT b.source_bytes, a.mime_type " + AVAILABLE + " AND s.status = 'TRANSCRIBING'",
                (row, n) -> new StoredAudio(row.getBytes(1), row.getString(2)), recordId).stream().findFirst();
    }

    record AudioInfo(long assetId, String contentType, long length) {}

    AudioInfo forMember(long ownerId, long recordId) {
        return jdbc.query("SELECT a.id, a.mime_type, OCTET_LENGTH(b.source_bytes) " + AVAILABLE + " AND s.owner_id = ?",
                (row, n) -> new AudioInfo(row.getLong(1), row.getString(2), row.getLong(3)), recordId, ownerId)
                .stream().findFirst().orElseThrow(() -> new RecordFailure(404, "AUDIO_NOT_FOUND"));
    }

    byte[] read(long ownerId, long recordId, AudioInfo file, long start, long length) {
        // 메타데이터 조회 후 삭제되거나 소유권이 바뀌면 원본을 돌려주지 않는다. MySQL 위치는 1부터다.
        return jdbc.query("SELECT SUBSTRING(b.source_bytes, ?, ?) " + AVAILABLE + " AND s.owner_id = ? AND a.id = ?",
                (row, n) -> row.getBytes(1), start + 1, length, recordId, ownerId, file.assetId())
                .stream().findFirst().orElseThrow(() -> new RecordFailure(404, "AUDIO_NOT_FOUND"));
    }
}
