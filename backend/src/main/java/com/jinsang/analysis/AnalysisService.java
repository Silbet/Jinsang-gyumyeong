package com.jinsang.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.analysis.JudgmentClient.Conversation;
import com.jinsang.analysis.JudgmentClient.Line;
import com.jinsang.history.AnalysisSession;
import com.jinsang.history.AnalysisSessionRepository;
import com.jinsang.recording.RecordFailure;
import com.jinsang.transcript.MaskState;
import com.jinsang.transcript.ReviewStatus;
import com.jinsang.transcript.Speaker;
import com.jinsang.transcript.TranscriptRevisionRepository;
import com.jinsang.transcript.UtteranceRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AnalysisService {
    private final AnalysisSessionRepository sessions;
    private final TranscriptRevisionRepository revisions;
    private final UtteranceRepository utterances;
    private final JudgmentClient client;
    private final TransactionTemplate tx;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    AnalysisService(AnalysisSessionRepository sessions, TranscriptRevisionRepository revisions,
                    UtteranceRepository utterances, JudgmentClient client, PlatformTransactionManager manager,
                    JdbcTemplate jdbc, ObjectMapper json) {
        this.sessions = sessions;
        this.revisions = revisions;
        this.utterances = utterances;
        this.client = client;
        this.tx = new TransactionTemplate(manager);
        this.jdbc = jdbc;
        this.json = json;
    }

    private record Claim(String state, long revision, Conversation input) {}

    String analyse(long owner, long id) {
        Claim job = tx.execute(status -> claim(owner, id));
        if (job.input() == null) return job.state();
        // 모델 응답을 기다리는 동안 DB 연결과 잠금을 점유하지 않는다.
        try {
            Judgment result = client.evaluate(job.input());
            if (result == null) throw Judgment.invalid();
            result.validate(job.input());
            return tx.execute(status -> save(owner, id, job, result));
        } catch (RuntimeException ex) {
            var failure = ex instanceof RecordFailure known ? known : new RecordFailure(503, "ANALYSIS_FAILED");
            jdbc.update("""
                    UPDATE analysis_session SET status='FAILED', error_code=?
                    WHERE id=? AND owner_id=? AND status='PROCESSING' AND current_version=?
                    """, failure.getMessage(), id, owner, job.input().version());
            throw failure;
        }
    }

    private Claim claim(long owner, long id) {
        var session = sessions.lockOwned(id, owner).filter(s -> s.getStatus() != AnalysisSession.State.DELETING
                && s.getStatus() != AnalysisSession.State.RECEIVING).orElseThrow(RecordFailure::missing);
        String state = session.getStatus().name();
        if (Set.of("COMPLETED", "NEEDS_INFO", "LIMIT_REACHED", "PROCESSING").contains(state)) {
            return new Claim(state, 0, null);
        }
        int version = session.getCurrentVersion();
        if (!Set.of("PENDING_REVIEW", "FAILED").contains(state) || version < 1 || version > 3) {
            throw reviewRequired();
        }
        var revision = revisions.findBySessionIdAndVersionNo(id, version)
                .filter(t -> t.getMaskState() == MaskState.REVIEWED && t.getConfirmedAt() != null
                        && t.getEmployeeSpeaker() != null && t.getEmployeeSpeaker().isAssignedRoleSpeaker()
                        && t.getUserSpeaker() != null && t.getUserSpeaker().isAssignedRoleSpeaker())
                .orElseThrow(AnalysisService::reviewRequired);
        Speaker employee = revision.getEmployeeSpeaker();
        var lines = utterances.findByRevisionIdOrderBySeqNoAsc(revision.getId()).stream().map(u -> {
            if (u.getReviewStatus() != ReviewStatus.CONFIRMED || !u.getSpeaker().isAssignedRoleSpeaker()) {
                throw reviewRequired();
            }
            return new Line(u.getId(), role(employee, u.getSpeaker()), u.getRedactedText(), u.getOrigin().name());
        }).toList();
        if (lines.stream().map(Line::role).distinct().count() != 2) throw reviewRequired();
        var input = new Conversation(revision.getVersionNo(), role(employee, revision.getUserSpeaker()),
                revision.getContextRedacted(), lines);
        jdbc.update("UPDATE analysis_session SET status='PROCESSING', error_code=NULL WHERE id=? AND owner_id=?", id, owner);
        return new Claim("PROCESSING", revision.getId(), input);
    }

    private String save(long owner, long id, Claim job, Judgment result) {
        sessions.lockOwned(id, owner).filter(s -> s.getStatus() == AnalysisSession.State.PROCESSING
                && s.getCurrentVersion() == job.input.version()).orElseThrow(RecordFailure::missing);
        int attemptNo = job.input().version();
        String key = (attemptNo == 1 ? "initial-" : "supplement-" + (attemptNo - 1) + "-") + job.revision;
        String fingerprint = fingerprint(write(job.input));
        if (result.deferred()) {
            jdbc.update("""
                    INSERT INTO analysis_result (session_id, revision_id, attempt_no, request_key, request_fingerprint,
                        status, disposition, missing_context_json, prompt_version)
                    VALUES (?,?,?,?,?,'SUCCEEDED','DEFERRED',?,'review-v1')
                    """, id, job.revision, attemptNo, key, fingerprint,
                    write(new Judgment.Missing(result.reason(), result.questions())));
        } else {
            var employee = result.level("EMPLOYEE");
            var customer = result.level("CUSTOMER");
            jdbc.update("""
                    INSERT INTO analysis_result (session_id, revision_id, attempt_no, request_key, request_fingerprint,
                        status, disposition, employee_level, customer_level, verdict, summary, empathy_text,
                        assessments_json, response_json, prompt_version)
                    VALUES (?,?,?,?,?,'SUCCEEDED','FINAL',?,?,?,?,?,?,?,'review-v1')
                    """, id, job.revision, attemptNo, key, fingerprint, employee.name(), customer.name(),
                    Judgment.verdict(employee, customer), result.summary(), result.empathy(), write(result.findings()),
                    write(new Judgment.Response(result.advice(), result.example())));
            long resultId = jdbc.queryForObject("SELECT id FROM analysis_result WHERE final_session_id=?", Long.class, id);
            int index = 0;
            for (var finding : result.findings()) {
                String assessment = "finding-" + index++;
                for (long turn : finding.evidenceIds()) {
                    jdbc.update("""
                            INSERT INTO analysis_evidence (result_id, utterance_id, revision_id, assessment_key)
                            VALUES (?,?,?,?)
                            """, resultId, turn, job.revision, assessment);
                }
            }
        }
        String next = result.deferred() ? (attemptNo >= 3 ? "LIMIT_REACHED" : "NEEDS_INFO") : "COMPLETED";
        jdbc.update("UPDATE analysis_session SET status=?, error_code=NULL WHERE id=? AND owner_id=?", next, id, owner);
        return next;
    }

    private static String role(Speaker employee, Speaker speaker) {
        return employee == speaker ? "EMPLOYEE" : "CUSTOMER";
    }

    private static RecordFailure reviewRequired() {
        return new RecordFailure(409, "REVIEW_REQUIRED");
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw Judgment.invalid();
        }
    }

    private static String fingerprint(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
