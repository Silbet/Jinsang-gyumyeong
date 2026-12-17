package com.jinsang.health;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jinsang.testing.IsolatedTestDatabase;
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
        IsolatedTestDatabase.pin(registry, url, "sa", "", "classpath:db/migration", "none");
    }


    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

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
