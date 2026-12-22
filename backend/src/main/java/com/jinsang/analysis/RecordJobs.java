package com.jinsang.analysis;

import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import com.jinsang.transcript.TranscriptDomainException;
import com.jinsang.transcript.TranscriptService;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import com.jinsang.work.RecordJobLease;
import com.jinsang.work.RecordCapacity;
import java.util.Set;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Profile;
import java.util.UUID;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

// Cached MySQL test contexts share one schema. Only the job fixture should consume its queue.
@Profile("!test & (!mysql-it | worker-it)")
@RestController
@RequestMapping("/api/v1/records/{recordId}/jobs")
class RecordJobs {
    private final SessionAuth auth;
    private final JdbcTemplate db;
    private final TranscriptService transcripts;
    private final AnalysisService analysis;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(RecordCapacity.MAX_RUNNING,
            RecordCapacity.MAX_RUNNING, 0, TimeUnit.SECONDS,
            new SynchronousQueue<>());
    private final TransactionTemplate tx;
    private final RecordJobLease leases;
    private final RecordCapacity capacity;

    RecordJobs(SessionAuth auth, JdbcTemplate db, TranscriptService transcripts, AnalysisService analysis,
               TransactionTemplate tx, RecordJobLease leases, RecordCapacity capacity) {
        this.capacity = capacity;
        this.tx = tx;
        this.leases = leases;
        this.auth = auth;
        this.db = db;
        this.transcripts = transcripts;
        this.analysis = analysis;
    }

    record Request(String phase, Integer versionNo) {}
    record Receipt(long recordId, UUID jobId, String status, String code) {}

    private record Job(String key, long owner, long record, int version) {}

    private long owner(HttpServletRequest req, long id) {
        long member = auth.authenticatedMemberId(req).orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        if (db.queryForList("SELECT id FROM analysis_session WHERE id=? AND owner_id=? AND saved_at IS NOT NULL",
                Long.class, id, member).isEmpty()) throw RecordFailure.missing();
        return member;
    }

    @PostMapping
    ResponseEntity<Receipt> start(@PathVariable String recordId, @RequestBody Request body, HttpServletRequest req) {
        if (!auth.isSameOriginMutation(req)) throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        long id = RecordFailure.parseRecordId(recordId);
        long member = owner(req, id);
        boolean stt = "STT".equals(body.phase()) && body.versionNo() == null;
        if (!stt && !("ANALYSIS".equals(body.phase()) && body.versionNo() != null
                && body.versionNo() >= 1 && body.versionNo() <= 3)) throw new RecordFailure(400, "INVALID_REQUEST");
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(enqueue(member, id, body));
    }

    Receipt enqueue(long member, long id, Request body) {
        int version = body.versionNo() == null ? 0 : body.versionNo();
        return tx.execute(status -> {
            // Serialize only admission, never external I/O.
            db.queryForObject("SELECT id FROM record_job_gate WHERE id=1 FOR UPDATE", Integer.class);
            if (db.queryForList("SELECT id FROM analysis_session WHERE owner_id=? AND id=? FOR UPDATE",
                    Long.class, member, id).isEmpty()) throw RecordFailure.missing();
            var active = jobs("WHERE j.state IN ('QUEUED','RUNNING')");
            int busy = 0;
            for (Job job : active) {
                if (job.owner != member) continue;
                if (job.record == id) {
                    if (job.version != version) throw new RecordFailure(409, "RECORD_BUSY");
                    return new Receipt(id, UUID.fromString(job.key), "PENDING", null);
                }
                busy++;
            }
            if (busy >= RecordCapacity.PER_MEMBER) throw new RecordFailure(429, "RATE_LIMITED");
            if (active.size() >= 15) throw new RecordFailure(503, "RECORD_BUSY");
            UUID key = UUID.randomUUID();
            db.update("INSERT INTO record_job(job_id,session_id,requested_version,state) VALUES (?,?,?,'QUEUED')",
                    key.toString(), id, version);
            return new Receipt(id, key, "PENDING", null);
        });
    }

    private java.util.List<Job> jobs(String filter) {
        return db.query("""
                SELECT j.job_id,s.owner_id,j.session_id,j.requested_version
                FROM record_job j JOIN analysis_session s ON s.id=j.session_id
                """ + filter, (rs, n) -> new Job(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getInt(4)));
    }

    @Scheduled(fixedDelay = 1000)
    void dispatch() {
        for (Job job : jobs("WHERE j.state='QUEUED' ORDER BY j.created_at LIMIT 15")) {
            if (!capacity.acquire(job.owner)) continue;
            try {
                workers.execute(() -> {
                    try {
                        run(job);
                    } finally {
                        capacity.release(job.owner);
                    }
                });
            } catch (RejectedExecutionException full) {
                capacity.release(job.owner);
                break; // Still QUEUED in MySQL.
            }
        }
    }

    private void run(Job job) {
        if (db.update("UPDATE record_job SET state='RUNNING' WHERE job_id=? AND state='QUEUED'", job.key) != 1) return;
        String error = null;
        try {
            if (job.version == 0) transcripts.transcribeAndStore(job.owner, job.record);
            else if ("PROCESSING".equals(analysis.analyse(job.owner, job.record, job.version))) return;
        } catch (TranscriptDomainException ex) {
            if ("STT_IN_PROGRESS".equals(ex.code())) return;
            error = ex.code();
        } catch (RecordFailure ex) {
            error = ex.getMessage();
        } catch (RuntimeException ex) {
            error = "JOB_FAILED";
        }
        finish(job, error);
    }

    private void finish(Job job, String error) {
        db.update("UPDATE record_job SET state=?, error_code=? WHERE job_id=? AND state='RUNNING'",
                error == null ? "DONE" : "FAILED", error, job.key);
    }

    // Never resend a RUNNING job after a crash. Recover from the fenced session instead.
    @Scheduled(fixedDelay = 5000)
    void reconcile() {
        for (Job job : jobs("WHERE j.state='RUNNING' AND j.changed_at < CURRENT_TIMESTAMP(3)-INTERVAL 30 SECOND")) {
            tx.executeWithoutResult(status -> {
                leases.recover(job.owner, job.record);
                db.query("SELECT status,current_version,error_code FROM analysis_session WHERE id=? AND owner_id=? FOR UPDATE",
                        (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    String state = rs.getString(1);
                    int version = rs.getInt(2);
                    if (Set.of("PROCESSING", "TRANSCRIBING").contains(state)) return;
                    boolean done = job.version == 0 ? version > 0 : version == job.version &&
                            Set.of("COMPLETED", "NEEDS_INFO", "LIMIT_REACHED").contains(state);
                    String error = rs.getString(3);
                    finish(job, done ? null : error == null ? "JOB_INTERRUPTED" : error);
                }, job.record, job.owner);
            });
        }
        db.update("DELETE FROM record_job WHERE state IN ('FAILED','DONE') AND changed_at < CURRENT_TIMESTAMP(3)-INTERVAL 1 DAY LIMIT 100");
    }

    @GetMapping("/{key}")
    ResponseEntity<Receipt> poll(@PathVariable String recordId, @PathVariable UUID key, HttpServletRequest req) {
        long id = RecordFailure.parseRecordId(recordId);
        long member = owner(req, id);
        Receipt receipt = db.query("""
                SELECT j.state,j.error_code FROM record_job j JOIN analysis_session s ON s.id=j.session_id
                WHERE j.job_id=? AND j.session_id=? AND s.owner_id=?
                """, (rs, n) -> {
            String state = rs.getString(1);
            return new Receipt(id, key, Set.of("QUEUED", "RUNNING").contains(state) ? "PENDING" : state, rs.getString(2));
        }, key.toString(), id, member).stream().findFirst().orElseThrow(RecordFailure::missing);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(receipt);
    }

    @PreDestroy
    void close() { workers.shutdownNow(); }
}
