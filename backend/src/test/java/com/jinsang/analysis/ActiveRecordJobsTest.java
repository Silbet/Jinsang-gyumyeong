package com.jinsang.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;

class ActiveRecordJobsTest {
    @Test
    void returnsOnlyOwnersSavedQueuedAndRunningJobsWithNoStore() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:active_jobs_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(ds);
        db.execute("CREATE TABLE analysis_session(id BIGINT PRIMARY KEY, owner_id BIGINT, saved_at TIMESTAMP)");
        db.execute("CREATE TABLE record_job(job_id VARCHAR(36) PRIMARY KEY, session_id BIGINT, "
                + "requested_version INT, state VARCHAR(16), created_at TIMESTAMP)");
        db.update("INSERT INTO analysis_session VALUES (1, 10, CURRENT_TIMESTAMP), (2, 10, CURRENT_TIMESTAMP), "
                + "(3, 10, NULL), (4, 20, CURRENT_TIMESTAMP)");
        db.update("INSERT INTO record_job VALUES "
                + "('job-1', 1, 0, 'QUEUED', TIMESTAMP '2026-12-23 00:00:01'),"
                + "('job-2', 2, 1, 'RUNNING', TIMESTAMP '2026-12-23 00:00:02'),"
                + "('job-3', 2, 1, 'DONE', TIMESTAMP '2026-12-23 00:00:03'),"
                + "('job-4', 3, 0, 'QUEUED', TIMESTAMP '2026-12-23 00:00:04'),"
                + "('job-5', 4, 0, 'QUEUED', TIMESTAMP '2026-12-23 00:00:05')");

        var auth = mock(SessionAuth.class);
        var ownerReq = new MockHttpServletRequest("GET", "/api/v1/records/jobs/active");
        var anonReq = new MockHttpServletRequest("GET", "/api/v1/records/jobs/active");
        when(auth.authenticatedMemberId(ownerReq)).thenReturn(Optional.of(10L));
        when(auth.authenticatedMemberId(anonReq)).thenReturn(Optional.empty());

        var controller = new ActiveRecordJobs(db, auth);
        var response = controller.active(ownerReq);

        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).containsExactly(
                new ActiveRecordJobs.Active(1L, "job-1", "STT", "QUEUED"),
                new ActiveRecordJobs.Active(2L, "job-2", "ANALYSIS", "RUNNING"));
        assertThatThrownBy(() -> controller.active(anonReq))
                .isInstanceOf(RecordFailure.class)
                .hasMessage("AUTH_REQUIRED");
    }
}
