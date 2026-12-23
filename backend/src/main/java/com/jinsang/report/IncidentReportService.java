package com.jinsang.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.analysis.Judgment;
import com.jinsang.recording.RecordFailure;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class IncidentReportService {
    private static final String READ_REPORT = """
            SELECT s.id, s.status, s.recorded_at,
                   EXISTS (SELECT 1 FROM audio_asset a
                           JOIN recorded_audio_blob b ON b.audio_asset_id = a.id AND b.stt_consent_at IS NOT NULL
                          WHERE a.session_id = s.id AND a.status = 'ACTIVE') AS has_audio,
                   t.version_no, t.employee_speaker, t.context_redacted,
                   u.id AS turn_id, u.seq_no, u.speaker, u.redacted_text, u.origin, u.start_ms, u.end_ms,
                   r.id AS result_id, r.verdict, r.employee_level, r.customer_level, r.summary,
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

    private static final String DISCLAIMER =
            "본 보고서의 AI 해석·유형 분류는 검토된 대본에 기반한 참고 자료이며, 사실 확정이나 법적·징계 판단을 대신하지 않아요.";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    @Autowired
    IncidentReportService(JdbcTemplate jdbc, ObjectMapper json) {
        this(jdbc, json, Clock.systemUTC());
    }

    IncidentReportService(JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    IncidentReport generate(long ownerId, long recordId) {
        Snapshot snap = jdbc.query(READ_REPORT, rows -> {
            if (!rows.next()) return null;
            String status = rows.getString("status");
            Instant occurredAt = instant(rows, "recorded_at");
            boolean hasAudio = rows.getBoolean("has_audio");
            Integer version = rows.getObject("version_no", Integer.class);
            String employeeSpeaker = rows.getString("employee_speaker");
            String contextRedacted = rows.getString("context_redacted");
            Long resultId = rows.getObject("result_id", Long.class);
            String verdict = rows.getString("verdict");
            String employeeLevel = rows.getString("employee_level");
            String customerLevel = rows.getString("customer_level");
            String summary = rows.getString("summary");
            String prompt = rows.getString("prompt_version");
            String assessmentsRaw = rows.getString("assessments_json");
            String responseRaw = rows.getString("response_json");
            String missingRaw = rows.getString("missing_context_json");

            Map<Long, RawTurn> turnsById = new LinkedHashMap<>();
            do {
                Long turnId = rows.getObject("turn_id", Long.class);
                if (turnId != null) {
                    turnsById.putIfAbsent(turnId, new RawTurn(
                            turnId,
                            rows.getInt("seq_no"),
                            rows.getString("speaker"),
                            rows.getString("redacted_text"),
                            rows.getString("origin"),
                            rows.getObject("start_ms", Integer.class),
                            rows.getObject("end_ms", Integer.class)));
                }
            } while (rows.next());
            return new Snapshot(recordId, status, occurredAt, hasAudio, version, employeeSpeaker, contextRedacted,
                    resultId, verdict, employeeLevel, customerLevel, summary, prompt, assessmentsRaw, responseRaw,
                    missingRaw, List.copyOf(turnsById.values()));
        }, ownerId, recordId);

        if (snap == null) {
            throw RecordFailure.missing();
        }
        boolean completed = "COMPLETED".equals(snap.status);
        boolean deferred = "NEEDS_INFO".equals(snap.status) || "LIMIT_REACHED".equals(snap.status);
        if ((!completed && !deferred) || snap.version == null || snap.employeeSpeaker == null || snap.turns.isEmpty()) {
            throw new RecordFailure(409, "REPORT_NOT_READY");
        }
        if (completed && snap.resultId == null) {
            throw new RecordFailure(503, "RECORD_RESULT_UNAVAILABLE");
        }

        boolean currentPrompt = "review-v1".equals(snap.prompt) || "review-v2".equals(snap.prompt)
                || "review-v3".equals(snap.prompt) || (snap.prompt != null && snap.prompt.startsWith("tool-"));
        List<Judgment.Finding> findings = completed && currentPrompt && snap.assessmentsRaw != null
                ? List.of(readJson(snap.assessmentsRaw, Judgment.Finding[].class))
                : List.of();
        Judgment.Response response = completed && currentPrompt && snap.responseRaw != null
                ? readJson(snap.responseRaw, Judgment.Response.class)
                : null;
        Judgment.Missing missing = deferred && snap.missingRaw != null
                ? readJson(snap.missingRaw, Judgment.Missing.class)
                : null;

        boolean safetyMode = isSafety(snap.employeeLevel, snap.customerLevel, findings);
        List<String> incidentTypes = buildIncidentTypes(completed, findings);
        String aiSummary = completed
                ? snap.summary
                : (missing != null && missing.reason() != null ? missing.reason() : "추가 맥락이 필요해 결론을 유보한 기록이에요.");

        Map<Long, List<Judgment.Finding>> findingsByTurn = new LinkedHashMap<>();
        for (Judgment.Finding f : findings) {
            if (f.evidenceIds() == null) continue;
            for (Long turnId : f.evidenceIds()) {
                findingsByTurn.computeIfAbsent(turnId, k -> new ArrayList<>()).add(f);
            }
        }

        List<KeyUtterance> keyUtterances = buildKeyUtterances(snap, findingsByTurn);
        List<EmployeeResponse> employeeResponses = buildEmployeeResponses(snap, findingsByTurn);
        List<String> followUpChecks = buildFollowUpChecks(snap, completed, safetyMode, missing);

        return new IncidentReport(
                snap.recordId,
                clock.instant(),
                snap.occurredAt,
                completed ? "FINAL" : "DEFERRED",
                safetyMode,
                snap.version,
                snap.hasAudio,
                completed ? snap.verdict : null,
                completed ? snap.employeeLevel : null,
                completed ? snap.customerLevel : null,
                incidentTypes,
                aiSummary,
                response == null ? null : response.advice(),
                response == null ? null : response.example(),
                keyUtterances,
                employeeResponses,
                snap.contextRedacted,
                followUpChecks,
                DISCLAIMER);
    }

    private static boolean isSafety(String employeeLevel, String customerLevel, List<Judgment.Finding> findings) {
        if ("SEVERE".equals(employeeLevel) || "SEVERE".equals(customerLevel)) return true;
        return findings.stream().anyMatch(f -> f.level() == Judgment.Level.SEVERE
                || "성희롱·성적 접촉".equals(f.type())
                || "신체 위협·폭력".equals(f.type())
                || "신체 위협·폭력·기물 파손".equals(f.type()));
    }

    private static List<String> buildIncidentTypes(boolean completed, List<Judgment.Finding> findings) {
        if (!completed) {
            return List.of("판단 유보 (추가 확인 후 유형 확정)");
        }
        Set<String> types = new LinkedHashSet<>();
        for (Judgment.Finding f : findings) {
            if (f.level() != null && f.level().compareTo(Judgment.Level.CAUTION) >= 0
                    && f.type() != null && !f.type().isBlank()) {
                types.add(f.type());
            }
        }
        if (types.isEmpty()) {
            boolean mild = findings.stream().anyMatch(f -> f.level() == Judgment.Level.MILD);
            return List.of(mild ? "경미한 표현 (문제 행동 유형 미해당)" : "일반 응대 (문제 행동 유형 미해당)");
        }
        return List.copyOf(types);
    }

    private static List<KeyUtterance> buildKeyUtterances(Snapshot snap, Map<Long, List<Judgment.Finding>> byTurn) {
        List<RawTurn> selected = new ArrayList<>();
        for (RawTurn t : snap.turns) {
            if (byTurn.containsKey(t.turnId)) {
                selected.add(t);
            }
        }
        if (selected.isEmpty()) {
            selected = snap.turns.subList(0, Math.min(snap.turns.size(), 20));
        }
        List<KeyUtterance> result = new ArrayList<>(selected.size());
        for (RawTurn t : selected) {
            String role = snap.employeeSpeaker.equals(t.speaker) ? "EMPLOYEE" : "CUSTOMER";
            List<Judgment.Finding> matched = byTurn.getOrDefault(t.turnId, List.of());
            Set<String> types = new LinkedHashSet<>();
            Set<String> reasons = new LinkedHashSet<>();
            for (Judgment.Finding f : matched) {
                if (f.type() != null && !f.type().isBlank()) types.add(f.type());
                if (f.reason() != null && !f.reason().isBlank()) reasons.add(f.reason());
            }
            result.add(new KeyUtterance(
                    t.turnId, t.seqNo, role, t.startMs, t.endMs, t.redactedText, t.origin,
                    List.copyOf(types), List.copyOf(reasons)));
        }
        return List.copyOf(result);
    }

    private static List<EmployeeResponse> buildEmployeeResponses(Snapshot snap,
                                                                 Map<Long, List<Judgment.Finding>> byTurn) {
        List<EmployeeResponse> responses = new ArrayList<>();
        for (RawTurn t : snap.turns) {
            if (!snap.employeeSpeaker.equals(t.speaker)) continue;
            List<Judgment.Finding> matched = byTurn.getOrDefault(t.turnId, List.of());
            Judgment.Finding strongest = matched.stream()
                    .filter(f -> f.level() != null)
                    .max((a, b) -> a.level().compareTo(b.level()))
                    .orElse(null);
            responses.add(new EmployeeResponse(
                    t.turnId, t.seqNo, t.startMs, t.endMs, t.redactedText, t.origin,
                    strongest == null ? null : strongest.level().name(),
                    strongest == null ? null : strongest.type()));
            if (responses.size() >= 30) break;
        }
        return List.copyOf(responses);
    }

    private static List<String> buildFollowUpChecks(Snapshot snap, boolean completed, boolean safetyMode,
                                                    Judgment.Missing missing) {
        List<String> checks = new ArrayList<>();
        if (safetyMode) {
            checks.add("위협·신체·성적 침해 표현이 감지돼 현장 안전 확보 및 공식 절차(CCTV·목격자·관련 기관 신고 등) 확인이 우선 필요해요.");
        }
        if (!completed && missing != null) {
            if (missing.questions() != null) {
                for (String q : missing.questions()) {
                    if (q != null && !q.isBlank()) checks.add("판단 유보 확인 항목: " + q);
                }
            }
            if ("LIMIT_REACHED".equals(snap.status)) {
                checks.add("보완 횟수(2회)를 모두 사용해 결론을 유보한 상태예요. 현장 사실관계를 별도로 확인해 주세요.");
            }
        }
        boolean hasEditedOrManual = snap.turns.stream()
                .anyMatch(t -> "MANUAL".equals(t.origin) || "CORRECTED".equals(t.origin));
        if (hasEditedOrManual) {
            checks.add("사용자가 직접 추가하거나 수정한 발언이 포함되어 있어, 원본 녹음 및 현장 기록과 대조 확인이 필요해요.");
        }
        if (!snap.hasAudio) {
            checks.add("원본 녹음 파일이 삭제되어 검토된 대본을 기준으로 작성되었어요.");
        }
        if (completed && ("CAUTION".equals(snap.employeeLevel) || "SEVERE".equals(snap.employeeLevel))) {
            checks.add("직원 응대 발언에서도 주의 이상 패턴이 확인되어 양측 대화를 함께 점검해 주세요.");
        }
        if (checks.isEmpty()) {
            checks.add("특이 확인 항목은 없으나, 실제 매장 규정·결제 이력·CCTV 등 객관 자료와 함께 확인해 주세요.");
        }
        return List.copyOf(checks);
    }

    private <T> T readJson(String raw, Class<T> type) {
        try {
            return json.readValue(raw, type);
        } catch (JsonProcessingException ex) {
            throw new RecordFailure(503, "RECORD_RESULT_UNAVAILABLE");
        }
    }

    private static Instant instant(ResultSet rows, String column) throws SQLException {
        LocalDateTime timestamp = rows.getObject(column, LocalDateTime.class);
        return timestamp == null ? null : timestamp.toInstant(ZoneOffset.UTC);
    }

    private record RawTurn(long turnId, int seqNo, String speaker, String redactedText, String origin,
                           Integer startMs, Integer endMs) {}

    private record Snapshot(long recordId, String status, Instant occurredAt, boolean hasAudio, Integer version,
                            String employeeSpeaker, String contextRedacted, Long resultId, String verdict,
                            String employeeLevel, String customerLevel, String summary, String prompt,
                            String assessmentsRaw, String responseRaw, String missingRaw, List<RawTurn> turns) {}

    public record KeyUtterance(long turnId, int seqNo, String role, Integer startMs, Integer endMs,
                               String redactedText, String origin, List<String> citedTypes, List<String> aiReasons) {}

    public record EmployeeResponse(long turnId, int seqNo, Integer startMs, Integer endMs,
                                   String redactedText, String origin, String aiLevel, String aiType) {}

    public record IncidentReport(long recordId, Instant generatedAt, Instant occurredAt, String reportStatus,
                                 boolean safetyMode, int transcriptVersion, boolean hasAudio,
                                 String verdict, String employeeLevel, String customerLevel,
                                 List<String> incidentTypes, String aiSummary, String aiAdvice, String aiExample,
                                 List<KeyUtterance> keyUtterances, List<EmployeeResponse> employeeResponses,
                                 String userContextNote, List<String> followUpChecks, String disclaimer) {}
}
