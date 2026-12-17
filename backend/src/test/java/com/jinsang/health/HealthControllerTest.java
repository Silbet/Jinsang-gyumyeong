package com.jinsang.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jinsang.testing.IsolatedTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class HealthControllerTest {

    @DynamicPropertySource
    static void isolateDatabase(DynamicPropertyRegistry registry) {
        String url = "jdbc:h2:mem:jinsang_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        // With DATABASE_TO_LOWER, H2's built-in PUBLIC schema is named "public".
        IsolatedTestDatabase.pin(registry, url, "sa", "", "public", "classpath:db/migration", "none");
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @Test
    void migratesOnlyInTheH2DefaultSchema() {
        var config = flyway.getConfiguration();
        assertThat(config.getDefaultSchema()).isEqualTo("public");
        assertThat(config.getSchemas()).containsExactly("public");
        assertThat(config.isCreateSchemas()).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM public.flyway_schema_history WHERE version = '1'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.schemata WHERE LOWER(schema_name) = 'review_other'",
                Integer.class)).isZero();
    }

    @Test
    void reportsReadyAfterMigration() throws Exception {
        mvc.perform(get("/api/v1/health"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"status":"UP","database":"UP"}
                        """, JsonCompareMode.STRICT));
    }

    @Test
    void missingProbeReturnsOnlyPublicStatus() throws Exception {
        jdbc.update("DELETE FROM app_health_probe WHERE id = 1");
        expectUnavailable();
    }

    @Test
    void wrongEncodingIsNotReady() throws Exception {
        jdbc.update("UPDATE app_health_probe SET marker = '?' WHERE id = 1");
        expectUnavailable();
    }

    @Test
    void rejectsPost() throws Exception {
        mvc.perform(post("/api/v1/health")).andExpect(status().isMethodNotAllowed());
    }

    private void expectUnavailable() throws Exception {
        mvc.perform(get("/api/v1/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("""
                        {"status":"DOWN","database":"DOWN"}
                        """, JsonCompareMode.STRICT));
    }
}
