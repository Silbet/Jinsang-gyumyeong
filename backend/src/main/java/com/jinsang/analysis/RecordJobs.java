package com.jinsang.analysis;

import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import com.jinsang.transcript.TranscriptDomainException;
import com.jinsang.transcript.TranscriptService;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/records/{recordId}/jobs")
class RecordJobs {
    private final SessionAuth auth;
    private final JdbcTemplate db;
    private final TranscriptService transcripts;
    private final AnalysisService analysis;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(12));
    private final Map<UUID, Job> jobs = new HashMap<>();

    RecordJobs(SessionAuth auth, JdbcTemplate db, TranscriptService transcripts, AnalysisService analysis) {
        this.auth = auth;
        this.db = db;
        this.transcripts = transcripts;
        this.analysis = analysis;
    }

    record Request(String phase, Integer versionNo) {}
    record Receipt(long recordId, UUID jobId, String status, String code) {}

    private static final class Job {
        final UUID key = UUID.randomUUID();
        final long owner;
        final long record;
        final Request request;
        volatile Receipt result;
        volatile long finished;

        Job(long owner, long record, Request request) {
            this.owner = owner;
            this.record = record;
            this.request = request;
        }

        Receipt snapshot() {
            Receipt done = result;
            return done == null ? new Receipt(record, key, "PENDING", null) : done;
        }
    }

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

    synchronized Receipt enqueue(long member, long id, Request body) {
        prune();
        int busy = 0;
        for (Job job : jobs.values()) {
            if (job.owner != member || job.result != null) continue;
            if (job.record == id && job.request.equals(body)) return job.snapshot();
            busy++;
        }
        if (busy >= 2 || jobs.size() >= 4096) throw new RecordFailure(429, "RATE_LIMITED");
        Job job = new Job(member, id, body);
        jobs.put(job.key, job);
        try {
            workers.execute(() -> run(job));
        } catch (RejectedExecutionException full) {
            jobs.remove(job.key);
            throw new RecordFailure(503, "RECORD_BUSY");
        }
        return job.snapshot();
    }

    private void run(Job job) {
        String error = null;
        try {
            if (job.request.versionNo() == null) transcripts.transcribeAndStore(job.owner, job.record);
            else analysis.analyse(job.owner, job.record, job.request.versionNo());
        } catch (TranscriptDomainException ex) {
            error = ex.code();
        } catch (RecordFailure ex) {
            error = ex.getMessage();
        } catch (RuntimeException ex) {
            error = "JOB_FAILED";
        }
        job.finished = System.currentTimeMillis();
        job.result = new Receipt(job.record, job.key, error == null ? "DONE" : "FAILED", error);
    }

    @GetMapping("/{key}")
    ResponseEntity<Receipt> poll(@PathVariable String recordId, @PathVariable UUID key, HttpServletRequest req) {
        long id = RecordFailure.parseRecordId(recordId);
        long member = owner(req, id);
        synchronized (this) {
            prune();
            Job job = jobs.get(key);
            if (job == null || job.owner != member || job.record != id) throw RecordFailure.missing();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(job.snapshot());
        }
    }

    private void prune() {
        long cutoff = System.currentTimeMillis() - 600000;
        jobs.values().removeIf(j -> j.result != null && j.finished < cutoff);
    }

    @PreDestroy
    void close() { workers.shutdownNow(); }
}
