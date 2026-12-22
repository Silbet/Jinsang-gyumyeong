package com.jinsang.analysis;

import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("!test & (!mysql-it | worker-it)")
class ActiveRecordJobs {
    private final JdbcTemplate db;
    private final SessionAuth auth;

    ActiveRecordJobs(JdbcTemplate db, SessionAuth auth) {
        this.db = db;
        this.auth = auth;
    }

    record Active(long recordId, String jobId, String phase, String state) {}

    @GetMapping("/api/v1/records/jobs/active")
    ResponseEntity<List<Active>> active(HttpServletRequest request) {
        long member = auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        var jobs = db.query("""
                SELECT j.session_id, j.job_id, j.requested_version, j.state
                FROM record_job j JOIN analysis_session s ON s.id=j.session_id
                WHERE s.owner_id=? AND s.saved_at IS NOT NULL AND j.state IN ('QUEUED','RUNNING')
                ORDER BY j.created_at, j.job_id
                """, (rs, row) -> new Active(rs.getLong(1), rs.getString(2),
                rs.getInt(3) == 0 ? "STT" : "ANALYSIS", rs.getString(4)), member);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs);
    }
}
