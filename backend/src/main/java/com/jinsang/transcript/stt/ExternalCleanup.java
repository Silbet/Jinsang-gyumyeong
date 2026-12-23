package com.jinsang.transcript.stt;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** 각 단계는 전사 저장 트랜잭션 밖에서 커밋한다. 외부 요청 중 DB 잠금을 잡지 않는다. */
final class ExternalCleanup {
    private static final Logger log = LoggerFactory.getLogger(ExternalCleanup.class);
    private static final long MINUTE = 60_000L;
    private final JdbcTemplate jdbc;
    private final RestClient http;
    private final AssemblyAiProperties config;
    private final String endpoint;

    ExternalCleanup(JdbcTemplate jdbc, RestClient http, AssemblyAiProperties config) {
        this.jdbc = jdbc;
        this.http = http;
        this.config = config;
        endpoint = hash(config.getBaseUrl());
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9_-]{1,128}");
    }

    String begin() {
        String job = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO external_cleanup(job_id,endpoint_hash,created_ms,due_ms) VALUES(?,?,?,?)",
                job, endpoint, now, now + 35 * MINUTE);
        return job;
    }

    void uploaded(String job, String url) {
        if (jdbc.update("UPDATE external_cleanup SET upload_hash=? WHERE job_id=? AND due_ms IS NOT NULL",
                hash(url), job) != 1) throw new IllegalStateException("Missing cleanup job");
    }

    void identified(String job, String id) {
        if (jdbc.update("UPDATE external_cleanup SET transcript_id=?, upload_hash=NULL, before_id=NULL WHERE job_id=?",
                id, job) != 1) throw new IllegalStateException("Missing cleanup job");
    }

    void trackOrDelete(String job, String id) {
        try {
            identified(job, id);
        } catch (RuntimeException failure) {
            deleteNow(job, id);
            throw failure;
        }
    }

    void deleteNow(String id) {
        deleteNow(null, id);
    }

    private void deleteNow(String job, String id) {
        if (!config.isConfigured() || !validId(id)) return;
        try {
            for (int n = 0; n <= config.getDeleteRetryCount(); n++) {
                if (delete(id)) {
                    jdbc.update("""
                            DELETE FROM external_cleanup WHERE endpoint_hash=?
                            AND (transcript_id=? OR (job_id=? AND transcript_id IS NULL))
                            """, endpoint, id, job);
                    return;
                }
            }
            jdbc.update("UPDATE external_cleanup SET due_ms=? WHERE endpoint_hash=? AND transcript_id=?",
                    System.currentTimeMillis() + MINUTE, endpoint, id);
            log.warn("External deletion deferred");
        } catch (RuntimeException e) {
            log.warn("External cleanup pending after {}", e.getClass().getSimpleName());
        }
    }

    private boolean delete(String id) {
        try {
            int status = http.delete().uri(config.getBaseUrl() + "/v2/transcript/{id}", id)
                    .header(HttpHeaders.AUTHORIZATION, config.getApiKey())
                    .retrieve().toBodilessEntity().getStatusCode().value();
            return status == 200 || status == 204;
        } catch (HttpClientErrorException e) {
            return e.getStatusCode().value() == 404;
        } catch (RestClientException e) {
            return false;
        }
    }

    private record Job(String key, String upload, String id, String cursor, int attempts, long due) {}

    @Scheduled(scheduler = "cleanupScheduler", initialDelay = MINUTE, fixedDelay = MINUTE)
    public void recover() {
        if (!config.isConfigured()) return;
        try {
            List<Job> jobs = jdbc.query("""
                    SELECT job_id,upload_hash,transcript_id,before_id,attempts,due_ms FROM external_cleanup
                    WHERE endpoint_hash=? AND due_ms<=? ORDER BY due_ms LIMIT 10
                    """, (rs, i) -> new Job(rs.getString(1), rs.getString(2), rs.getString(3),
                    rs.getString(4), rs.getInt(5), rs.getLong(6)), endpoint, System.currentTimeMillis());
            for (Job job : jobs) {
                try {
                    recover(job);
                } catch (RuntimeException e) {
                    log.warn("External cleanup pending after {}", e.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException e) {
            log.error("External cleanup queue unavailable: {}", e.getClass().getSimpleName());
        }
    }

    private void recover(Job job) {
        // 다중 서버 선점과 작업 중 재시작을 위해 다음 시각을 호출 전에 저장한다.
        long next = System.currentTimeMillis() + MINUTE * Math.min(360, 2 << Math.min(job.attempts(), 8));
        if (jdbc.update("""
                UPDATE external_cleanup SET attempts=attempts+1,due_ms=?
                WHERE job_id=? AND due_ms=? AND attempts=?
                """, next, job.key(), job.due(), job.attempts()) != 1) return;
        if (job.attempts() == 5) log.warn("Repeated external cleanup failures require review");
        String id = job.id();
        if (id == null) {
            if (job.upload() == null) {
                jdbc.update("UPDATE external_cleanup SET due_ms=NULL WHERE job_id=? AND upload_hash IS NULL AND transcript_id IS NULL",
                        job.key());
                log.warn("Unidentified external upload requires manual review");
                return;
            }
            // ID가 확인된 삭제 작업은 계속 재시도한다. 목록 탐색만 최대 100페이지로 제한한다.
            if (job.attempts() >= 100) {
                park(job);
                return;
            }
            id = find(job);
            if (id == null) return;
            identified(job.key(), id);
        }
        if (validId(id) && delete(id)) {
            jdbc.update("DELETE FROM external_cleanup WHERE job_id=?", job.key());
        }
    }

    private void park(Job job) {
        if (jdbc.update("UPDATE external_cleanup SET due_ms=NULL WHERE job_id=? AND transcript_id IS NULL",
                job.key()) == 1) log.warn("External transcript lookup exhausted, manual review required");
    }

    // 공급자가 준 링크로 인증 헤더를 전달하지 않는다. 한 번에 한 페이지씩 확인한다.
    private String find(Job job) {
        String url = config.getBaseUrl() + "/v2/transcript?limit=100";
        if (validId(job.cursor())) url += "&before_id=" + job.cursor();
        Page page = http.get().uri(url).header(HttpHeaders.AUTHORIZATION, config.getApiKey())
                .retrieve().body(Page.class);
        if (page == null || page.transcripts() == null) return null;
        List<Item> items = page.transcripts();
        for (Item item : items) {
            if (validId(item.id()) && item.url() != null && hash(item.url()).equals(job.upload())) return item.id();
        }
        String cursor = !items.isEmpty() && page.details() != null && page.details().previous() != null
                ? items.get(items.size() - 1).id() : null;
        if (validId(cursor) && !cursor.equals(job.cursor())) {
            jdbc.update("UPDATE external_cleanup SET before_id=?,due_ms=? WHERE job_id=? AND transcript_id IS NULL",
                    cursor, System.currentTimeMillis() + MINUTE, job.key());
        } else if (job.attempts() >= 2) {
            park(job);
        } else {
            jdbc.update("UPDATE external_cleanup SET before_id=NULL WHERE job_id=? AND transcript_id IS NULL", job.key());
        }
        return null;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Page(List<Item> transcripts, @JsonProperty("page_details") Details details) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Details(@JsonProperty("prev_url") String previous) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Item(String id, @JsonProperty("audio_url") String url) {}
}
