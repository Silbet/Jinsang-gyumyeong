package com.jinsang.health;

import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

    private final JdbcTemplate jdbc;

    public HealthController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/v1/health")
    public ResponseEntity<HealthResponse> health() {
        try {
            String probe = jdbc.queryForObject("SELECT marker FROM app_health_probe WHERE id = 1", String.class);
            if ("진상규명 🔎".equals(probe)) {
                return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new HealthResponse("UP", "UP"));
            }
        } catch (DataAccessException ignored) {
            // SQL, 접속 주소, 계정 정보는 공개 응답에 포함하지 않는다.
        }
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .cacheControl(CacheControl.noStore())
                .body(new HealthResponse("DOWN", "DOWN"));
    }

    public record HealthResponse(String status, String database) {}
}
