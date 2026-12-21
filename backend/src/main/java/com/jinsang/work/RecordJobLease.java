package com.jinsang.work;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owner-scoped execution fence for a synchronous record job whose provider call outlives a DB transaction.
 * Expiration never resends work; only a fresh authenticated write can claim it again.
 */
@Component
public class RecordJobLease {
    public enum Phase {
        TRANSCRIPTION("TRANSCRIBING", 0, 1800, 1620, "STT_JOB_EXPIRED"),
        ANALYSIS("PROCESSING", 1, 90, 65, "ANALYSIS_JOB_EXPIRED");

        final String state;
        final int version;
        final int leaseSeconds;
        final int admissionSeconds;
        final String expired;

        Phase(String state, int version, int leaseSeconds, int admissionSeconds, String expired) {
            this.state = state;
            this.version = version;
            this.leaseSeconds = leaseSeconds;
            this.admissionSeconds = admissionSeconds;
            this.expired = expired;
        }
    }

    public record Claim(long owner, long id, Phase phase, int version, UUID generation) {}

    private final JdbcTemplate jdbc;
    public RecordJobLease(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recover(long owner, long id) {
        jdbc.update("""
                UPDATE analysis_session
                   SET error_code=CASE WHEN status='TRANSCRIBING' THEN 'STT_JOB_EXPIRED' ELSE 'ANALYSIS_JOB_EXPIRED' END,
                       status='FAILED', job_token=NULL, job_deadline=NULL
                 WHERE id=? AND owner_id=? AND job_token IS NOT NULL AND job_deadline <= CURRENT_TIMESTAMP(3)
                   AND ((status='TRANSCRIBING' AND current_version=0)
                        OR (status='PROCESSING' AND current_version BETWEEN 1 AND 3))
                """, id, owner);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Claim start(long owner, long id, Phase phase) {
        return start(owner, id, phase, phase.version);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Claim start(long owner, long id, Phase phase, int version) {
        if ((phase == Phase.TRANSCRIPTION && version != 0)
                || (phase == Phase.ANALYSIS && (version < 1 || version > 3))) {
            return null;
        }
        UUID generation = UUID.randomUUID();
        String allowed = phase == Phase.TRANSCRIPTION ? "('STORED','FAILED')" : "('PENDING_REVIEW','FAILED')";
        int n = jdbc.update("""
                UPDATE analysis_session
                   SET status=?, error_code=NULL, job_token=?, job_deadline=TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(3))
                 WHERE id=? AND owner_id=? AND current_version=? AND job_token IS NULL AND job_deadline IS NULL
                   AND status IN
                """ + allowed, phase.state, generation.toString(), phase.leaseSeconds, id, owner, version);
        return n == 1 ? new Claim(owner, id, phase, version, generation) : null;
    }

    public boolean canStartProvider(Claim claim) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM analysis_session
                 WHERE id=? AND owner_id=? AND status=? AND current_version=? AND job_token=?
                   AND job_deadline > TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(3)))
                """, Boolean.class, claim.id, claim.owner, claim.phase.state, claim.version,
                claim.generation.toString(), claim.phase.admissionSeconds));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockCurrent(Claim claim) {
        return !jdbc.queryForList("""
                SELECT id FROM analysis_session
                 WHERE id=? AND owner_id=? AND status=? AND current_version=? AND job_token=?
                   AND job_deadline > CURRENT_TIMESTAMP(3)
                 FOR UPDATE
                """, Long.class, claim.id, claim.owner, claim.phase.state,
                claim.version, claim.generation.toString()).isEmpty();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean publish(Claim claim, String terminalState) {
        int nextVersion;
        if (claim.phase == Phase.TRANSCRIPTION && "PENDING_REVIEW".equals(terminalState)) {
            nextVersion = 1;
        } else if (claim.phase == Phase.ANALYSIS && ("COMPLETED".equals(terminalState)
                || "NEEDS_INFO".equals(terminalState)
                || ("LIMIT_REACHED".equals(terminalState) && claim.version >= 3))) {
            nextVersion = claim.version;
        } else {
            throw new IllegalArgumentException("Unexpected record state");
        }
        return jdbc.update("""
                UPDATE analysis_session
                   SET status=?, current_version=?, error_code=NULL, job_token=NULL, job_deadline=NULL
                 WHERE id=? AND owner_id=? AND status=? AND current_version=? AND job_token=?
                   AND job_deadline > CURRENT_TIMESTAMP(3)
                """, terminalState, nextVersion, claim.id, claim.owner, claim.phase.state, claim.version,
                claim.generation.toString()) == 1;
    }

    public void fail(Claim claim, String code) {
        if (code == null || !code.matches("[A-Z][A-Z0-9_]{0,49}")) code = "RECORD_JOB_FAILED";
        jdbc.update("""
                UPDATE analysis_session
                   SET status='FAILED', error_code=CASE WHEN job_deadline <= CURRENT_TIMESTAMP(3) THEN ? ELSE ? END,
                       job_token=NULL, job_deadline=NULL
                 WHERE id=? AND owner_id=? AND status=? AND current_version=? AND job_token=?
                """, claim.phase.expired, code, claim.id, claim.owner, claim.phase.state, claim.version,
                claim.generation.toString());
    }
}
