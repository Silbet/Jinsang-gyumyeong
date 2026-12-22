package com.jinsang.bootstrap;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

class ProductionSafetyTest {
    @Test
    void productionProfileRejectsLocalDatabaseAndInsecureOverrides() throws Exception {
        var env = new MockEnvironment();
        env.setActiveProfiles("prod");
        env.getPropertySources().addLast(new YamlPropertySourceLoader()
                .load("prod", new ClassPathResource("application-prod.yml")).get(0));
        env.setProperty("JG_DB_HOST", "db.example.invalid");
        env.setProperty("JG_ANALYSIS_ENDPOINT", "https://example.invalid");
        for (String key : new String[]{"db-password", "stt-key", "analysis-key", "JG_ANALYSIS_MODEL",
                "JG_AUDIO_REGION", "JG_AUDIO_BUCKET"}) env.setProperty(key, "synthetic");
        ProductionSafety.validate(env);
        env.setProperty("server.ssl.enabled", "false");
        assertThatThrownBy(() -> ProductionSafety.validate(env)).isInstanceOf(IllegalStateException.class);
        env.setProperty("server.ssl.enabled", "true");
        env.setProperty("spring.datasource.url", "jdbc:mysql://localhost/jinsang_dev");
        assertThatThrownBy(() -> ProductionSafety.validate(env)).isInstanceOf(IllegalStateException.class);
    }
}
