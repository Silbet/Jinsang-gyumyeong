package com.jinsang.history;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.analysis.Judgment;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class RecordDetailService {
    // One owner-scoped read keeps transcript, final verdict and audio availability in the same snapshot.
    private static final String READ_DETAIL = """
            SELECT s.id, s.status, s.recorded_at, s.saved_at,
                   CASE WHEN s.status IN ('TRANSCRIBING','PROCESSING') AND s.job_token IS NOT NULL
                          AND s.job_deadline <= CURRENT_TIMESTAMP(3) THEN 'FAILED' ELSE s.status END AS detail_status,
                   EXISTS (SELECT 1 FROM audio_asset a
                           JOIN recorded_audio_blob b ON b.audio_asset_id = a.id AND b.stt_consent_at IS NOT NULL
                          WHERE a.session_id = s.id AND a.status = 'ACTIVE') AS has_audio,
                   t.version_no, t.user_speaker, t.employee_speaker, t.context_redacted, t.confirmed_at,
                   u.id AS turn_id, u.seq_no, u.speaker, u.redacted_text, u.origin, u.mask_mode, u.start_ms, u.end_ms,
                   r.id AS result_id, r.verdict, r.employee_level, r.customer_level, r.summary, r.empathy_text,
                   r.prompt_version, r.assessments_json, r.response_json, d.missing_context_json
              FROM analysis_session s
              JOIN app_user m ON m.id = s.owner_id AND m.status = 'ACTIVE'
              LEFT JOIN analysis_result r
                ON s.status = 'COMPLETED' AND r.final_session_id = s.id
               AND r.status = 'SUCCEEDED' AND r.disposition = 'FINAL'
              LEFT JOIN transcript_revision t
                ON t.session_id = s.id AND t.mask_state = 'REVIEWED' AND t.confirmed_at IS NOT NULL
               AND ((s.status = 'COMPLETED' AND t.id = r.revision_id)
                 OR (s.status <> 'COMPLETED' AND t.version_no = s.current_version))
              LEFT JOIN analysis_result d
                ON s.status IN ('NEEDS_INFO','LIMIT_REACHED') AND d.revision_id = t.id
               AND d.session_id = s.id AND d.status = 'SUCCEEDED' AND d.disposition = 'DEFERRED'
              LEFT JOIN utterance u ON u.revision_id = t.id AND u.review_status = 'CONFIRMED'
             WHERE s.owner_id = ? AND s.id = ? AND s.saved_at IS NOT NULL
               AND s.status NOT IN ('RECEIVING', 'DELETING')
             ORDER BY u.seq_no
            """;

    private final JdbcTemplate jdbc;

    private final ObjectMapper json;

    RecordDetailService(JdbcTemplate jdbc, ObjectMapper json) {
        this.json = json;
        this.jdbc = jdbc;
    }

    Optional<Detail> find(long ownerId, long recordId) {
        return jdbc.query(READ_DETAIL, rows -> {
            if (!rows.next()) {
                return Optional.empty();
            }

            long id = rows.getLong("id");
            String detailStatus = rows.getString("detail_status");
            Status status = status(detailStatus);
            Instant recordedAt = instant(rows, "recorded_at");
            Instant savedAt = instant(rows, "saved_at");
            boolean hasAudio = rows.getBoolean("has_audio");
            Integer version = rows.getObject("version_no", Integer.class);
            int supplementRemaining = "NEEDS_INFO".equals(detailStatus) && version != null
                    ? Math.max(0, 3 - version)
                    : 0;
            String self = rows.getString("user_speaker");
            String employee = rows.getString("employee_speaker");
            String context = rows.getString("context_redacted");
            Instant confirmedAt = instant(rows, "confirmed_at");
            String prompt = rows.getString("prompt_version");
            boolean current = "review-v1".equals(prompt) || "review-v2".equals(prompt) || "review-v3".equals(prompt)
                    || (prompt != null && prompt.startsWith("tool-"));
            var missing = read(rows.getString("missing_context_json"), Judgment.Missing.class);
            Result result = rows.getObject("result_id") == null ? null : new Result(
                    rows.getString("verdict"), rows.getString("employee_level"), rows.getString("customer_level"),
                    rows.getString("summary"), rows.getString("empathy_text"),
                    current ? List.of(read(rows.getString("assessments_json"), Judgment.Finding[].class)) : List.of(),
                    current ? read(rows.getString("response_json"), Judgment.Response.class) : null);

            List<Turn> turns = new ArrayList<>();
            do {
                if (rows.getObject("turn_id") != null) {
                    turns.add(new Turn(rows.getLong("turn_id"), rows.getInt("seq_no"), rows.getString("speaker"),
                            rows.getString("redacted_text"), rows.getString("origin"), rows.getString("mask_mode"),
                            rows.getObject("start_ms", Integer.class), rows.getObject("end_ms", Integer.class)));
                }
            } while (rows.next());

            if (status == Status.COMPLETED && (result == null || version == null || turns.isEmpty())) {
                throw new ResultNotReady();
            }
            Transcript transcript = version == null ? null
                    : new Transcript(version, self, employee, context, confirmedAt, List.copyOf(turns));
            return Optional.of(new Detail(
                    id, status, recordedAt, savedAt, hasAudio, transcript, result, missing, supplementRemaining));
        }, ownerId, recordId);
    }

    private <T> T read(String raw, Class<T> type) {
        if (raw == null) return null;
        try {
            return json.readValue(raw, type);
        } catch (JsonProcessingException ex) {
            throw new ResultNotReady();
        }
    }
    private static Status status(String stored) {
        return "LIMIT_REACHED".equals(stored) ? Status.NEEDS_INFO : Status.valueOf(stored);
    }

    private static Instant instant(ResultSet rows, String column) throws SQLException {
        LocalDateTime timestamp = rows.getObject(column, LocalDateTime.class);
        return timestamp == null ? null : timestamp.toInstant(ZoneOffset.UTC);
    }

    enum Status {
        STORED, TRANSCRIBING, PENDING_REVIEW, PROCESSING, COMPLETED, NEEDS_ROLE, NEEDS_INFO, FAILED
    }

    record Detail(long recordId, Status status, Instant recordedAt, Instant savedAt, boolean hasAudio,
                  Transcript transcript, Result result, Judgment.Missing missing, int supplementRemaining) {}

    record Transcript(int version, String userSpeaker, String employeeSpeaker, String contextRedacted,
                      Instant confirmedAt, List<Turn> turns) {}

    record Turn(long turnId, int seqNo, String speaker, String redactedText, String origin, String maskMode,
                Integer startMs, Integer endMs) {}

    record Result(String verdict, String employeeLevel, String customerLevel, String summary, String empathy,
                  List<Judgment.Finding> findings, Judgment.Response response) {}

    static final class ResultNotReady extends RuntimeException {}
}
