package com.jinsang.recording;

import com.jinsang.transcript.audio.StoredAudio;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class OriginalAudioStorage {
    private final JdbcTemplate jdbc;

    public OriginalAudioStorage(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<StoredAudio> loadOriginalAudio(long recordId) {
        // 전사 서비스가 소유권을 검사하고 TRANSCRIBING을 선점한 뒤에만 읽는다.
        return find(" AND s.status = 'TRANSCRIBING'", recordId);
    }

    StoredAudio forMember(long ownerId, long recordId) {
        return find(" AND s.owner_id = ?", recordId, ownerId)
                .orElseThrow(() -> new RecordFailure(404, "AUDIO_NOT_FOUND"));
    }

    private Optional<StoredAudio> find(String restriction, Object... parameters) {
        return jdbc.query("""
                SELECT b.source_bytes, a.mime_type FROM analysis_session s
                JOIN app_user m ON m.id = s.owner_id AND m.status = 'ACTIVE'
                JOIN audio_asset a ON a.session_id = s.id AND a.status = 'ACTIVE'
                JOIN recorded_audio_blob b ON b.audio_asset_id = a.id AND b.stt_consent_at IS NOT NULL
                WHERE s.id = ? AND s.saved_at IS NOT NULL AND s.status NOT IN ('RECEIVING','DELETING')
                """ + restriction, (row, n) -> new StoredAudio(row.getBytes(1), row.getString(2)),
                parameters).stream().findFirst();
    }
}
