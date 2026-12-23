package com.jinsang.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jinsang.analysis.JudgmentClient.Conversation;
import com.jinsang.analysis.JudgmentClient.Line;
import com.jinsang.analysis.rule.JudgmentRuleRepository;
import com.jinsang.history.AnalysisSession;
import com.jinsang.history.AnalysisSessionRepository;
import com.jinsang.recording.RecordFailure;
import com.jinsang.transcript.MaskState;
import com.jinsang.transcript.ReviewStatus;
import com.jinsang.transcript.Speaker;
import com.jinsang.transcript.TranscriptRevisionRepository;
import com.jinsang.transcript.Utterance;
import com.jinsang.transcript.UtteranceRepository;
import com.jinsang.work.RecordJobLease;
import com.jinsang.work.RecordJobLease.Phase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class AnalysisService {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AnalysisService.class);
    private final AnalysisSessionRepository sessions;
    private final TranscriptRevisionRepository revisions;
    private final UtteranceRepository utterances;
    private final JudgmentClient client;
    private final JudgmentRuleRepository rules;
    private final TransactionTemplate tx;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final RecordJobLease leases;

    AnalysisService(AnalysisSessionRepository sessions, TranscriptRevisionRepository revisions,
                    UtteranceRepository utterances, JudgmentClient client, JudgmentRuleRepository rules,
                    PlatformTransactionManager manager, JdbcTemplate jdbc, ObjectMapper json, RecordJobLease leases) {
        this.sessions = sessions;
        this.revisions = revisions;
        this.utterances = utterances;
        this.client = client;
        this.rules = rules;
        this.tx = new TransactionTemplate(manager);
        this.jdbc = jdbc;
        this.json = json;
        this.leases = leases;
    }

    private record Claim(String state, long revision, Conversation input, RecordJobLease.Claim lease) {}

    String analyse(long owner, long id, int expectedVersion) {
        if (expectedVersion < 1 || expectedVersion > 3) {
            throw new RecordFailure(400, "INVALID_REQUEST");
        }
        Claim job = tx.execute(status -> claim(owner, id, expectedVersion));
        if (job.input() == null) return job.state();
        // 모델 응답을 기다리는 동안 DB 연결과 잠금을 점유하지 않는다.
        try {
            if (!leases.canStartProvider(job.lease())) throw expired();
            // 기존 확정본에도 직접 추가한 발언만 있는 화자가 있을 수 있다.
            boolean bothRecorded = job.input().turns().stream().filter(line -> !"MANUAL".equals(line.origin()))
                    .map(Line::role).distinct().count() == 2;
            Judgment result = bothRecorded ? client.evaluate(job.input())
                    : new Judgment("NEEDS_INFO", null, null, null, null, null,
                            "한쪽 화자의 발언이 모두 직접 추가되어 녹음 근거가 부족해요.",
                            List.of("녹음에서 두 사람의 발언을 확인하고, 섞인 발언은 다른 화자로 분리할 수 있나요?"));
            if (result == null) throw Judgment.invalid();
            result.validate(job.input());
            return tx.execute(status -> save(id, job, result));
        } catch (RuntimeException ex) {
            var failure = ex instanceof RecordFailure known ? known : new RecordFailure(503, "ANALYSIS_FAILED");
            // 외부 응답과 예외 메시지에는 대본이나 인증 정보가 포함될 수 있다.
            String code = failure.getMessage();
            LOG.warn("Analysis failed: code={}, cause={}",
                    code != null && code.matches("[A-Z_]{1,64}") ? code : "ANALYSIS_FAILED",
                    ex.getClass().getSimpleName());
            try {
                leases.fail(job.lease(), failure.getMessage());
            } catch (RuntimeException ignored) {
                // Preserve the original error; the exact lease can still expire.
            }
            throw failure;
        }
    }

    private Claim claim(long owner, long id, int expectedVersion) {
        leases.recover(owner, id);
        var session = sessions.lockOwned(id, owner).filter(s -> s.getStatus() != AnalysisSession.State.DELETING
                && s.getStatus() != AnalysisSession.State.RECEIVING).orElseThrow(RecordFailure::missing);
        String state = session.getStatus().name();
        int version = session.getCurrentVersion();
        if (version == 0) {
            throw reviewRequired();
        }
        if (version != expectedVersion) {
            throw versionMismatch();
        }
        if (Set.of("COMPLETED", "NEEDS_INFO", "LIMIT_REACHED", "PROCESSING").contains(state)) {
            return new Claim(state, 0, null, null);
        }
        if (!Set.of("PENDING_REVIEW", "FAILED").contains(state) || version < 1 || version > 3) {
            throw reviewRequired();
        }
        var revision = revisions.findBySessionIdAndVersionNo(id, version)
                .filter(t -> t.getMaskState() == MaskState.REVIEWED && t.getConfirmedAt() != null
                        && t.getEmployeeSpeaker() != null && t.getEmployeeSpeaker().isAssignedRoleSpeaker()
                        && t.getUserSpeaker() != null && t.getUserSpeaker().isAssignedRoleSpeaker())
                .orElseThrow(AnalysisService::reviewRequired);
        Speaker employee = revision.getEmployeeSpeaker();
        var turns = utterances.findByRevisionIdOrderBySeqNoAsc(revision.getId());
        var lines = IntStream.range(0, turns.size()).mapToObj(i -> {
            var u = turns.get(i);
            if (u.getReviewStatus() != ReviewStatus.CONFIRMED || !u.getSpeaker().isAssignedRoleSpeaker()) {
                throw reviewRequired();
            }
            return new Line(u.getId(), role(employee, u.getSpeaker()), u.getRedactedText(), u.getOrigin().name(),
                    i > 0 && overlaps(turns.get(i - 1), u));
        }).toList();
        if (lines.stream().map(Line::role).distinct().count() != 2) throw reviewRequired();
        var lease = leases.start(owner, id, Phase.ANALYSIS, version);
        if (lease == null) throw reviewRequired();
        // D-004: 최초 분석 선점 시 기준 버전을 대본 리비전에 고정해 기술 재시도에도 동일 버전을 유지한다.
        String pinnedRuleVersion = revision.pinRuleVersionIfAbsent(rules.currentVersion());
        revisions.save(revision);
        var input = new Conversation(revision.getVersionNo(), role(employee, revision.getUserSpeaker()),
                revision.getContextRedacted(), lines, pinnedRuleVersion);
        return new Claim("PROCESSING", revision.getId(), input, lease);
    }

    static boolean overlaps(Utterance a, Utterance b) {
        return a.getSpeaker() != b.getSpeaker() && a.getStartMs() != null && b.getStartMs() != null
                && a.getEndMs() != null && b.getEndMs() != null
                && Math.max(a.getStartMs(), b.getStartMs()) < Math.min(a.getEndMs(), b.getEndMs());
    }

    private String save(long id, Claim job, Judgment result) {
        if (!leases.lockCurrent(job.lease())) throw expired();
        if (result.ruleVersion() != null && job.input().ruleVersion() != null
                && !job.input().ruleVersion().equals(result.ruleVersion())) {
            throw Judgment.invalid();
        }
        int attemptNo = job.input().version();
        String key = (attemptNo == 1 ? "initial-" : "supplement-" + (attemptNo - 1) + "-") + job.revision;
        String fingerprint = fingerprint(write(job.input));
        String promptVersion = result.ruleVersion() != null ? "tool-" + result.ruleVersion() : "review-v3";
        if (result.deferred()) {
            jdbc.update("""
                    INSERT INTO analysis_result (session_id, revision_id, attempt_no, request_key, request_fingerprint,
                        status, disposition, missing_context_json, prompt_version)
                    VALUES (?,?,?,?,?,'SUCCEEDED','DEFERRED',?,?)
                    """, id, job.revision, attemptNo, key, fingerprint,
                    write(new Judgment.Missing(result.reason(), result.questions())), promptVersion);
        } else {
            var employee = result.level("EMPLOYEE");
            var customer = result.level("CUSTOMER");
            jdbc.update("""
                    INSERT INTO analysis_result (session_id, revision_id, attempt_no, request_key, request_fingerprint,
                        status, disposition, employee_level, customer_level, verdict, summary, empathy_text,
                        assessments_json, response_json, prompt_version)
                    VALUES (?,?,?,?,?,'SUCCEEDED','FINAL',?,?,?,?,?,?,?,?)
                    """, id, job.revision, attemptNo, key, fingerprint, employee.name(), customer.name(),
                    Judgment.verdict(employee, customer), result.summary(), result.empathy(), write(result.displayFindings()),
                    write(new Judgment.Response(result.advice(), result.example(), result.situationTitle())), promptVersion);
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
        if (!leases.publish(job.lease(), next)) throw expired();
        return next;
    }

    private static String role(Speaker employee, Speaker speaker) {
        return employee == speaker ? "EMPLOYEE" : "CUSTOMER";
    }

    private static RecordFailure expired() {
        return new RecordFailure(409, "ANALYSIS_JOB_EXPIRED");
    }

    private static RecordFailure versionMismatch() {
        return new RecordFailure(409, "ANALYSIS_VERSION_MISMATCH");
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
