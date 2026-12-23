package com.jinsang.bootstrap;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

class RailwayDemoSafetyTest {
    private MockEnvironment demo() throws Exception {
        var env = new MockEnvironment();
        env.setActiveProfiles("railway-demo");
        env.getPropertySources().addLast(new YamlPropertySourceLoader()
                .load("demo", new ClassPathResource("application-railway-demo.yml")).get(0));
        env.setProperty("RAILWAY_PUBLIC_DOMAIN", "demo.up.railway.app");
        env.setProperty("JG_DEMO_DB_PASSWORD", "synthetic");
        return env;
    }

    @Test
    void explicitOptInRequiresBothKeysAndApprovedHosts() throws Exception {
        var env = demo();
        env.setProperty("JG_DEMO_AI_ENABLED", "true");
        env.setProperty("JG_ANALYSIS_MODEL", "synthetic");
        env.setProperty("JG_ANALYSIS_ENDPOINT", "https://gms.ssafy.io/v1/chat/completions");
        env.setProperty("JG_STT_ASSEMBLYAI_API_KEY", "synthetic");
        assertThatThrownBy(() -> RailwayDemoSafety.validate(env)).isInstanceOf(IllegalStateException.class);
        env.setProperty("JG_ANALYSIS_API_KEY", "synthetic");
        RailwayDemoSafety.validate(env);
        for (String url : new String[]{"http://gms.ssafy.io/v1/responses", "https://other.invalid/v1/responses",
                "https://gms.ssafy.io/v1/responses?query=x"}) {
            env.setProperty("JG_ANALYSIS_ENDPOINT", url);
            assertThatThrownBy(() -> RailwayDemoSafety.validate(env)).isInstanceOf(IllegalStateException.class);
        }
        env.setProperty("JG_ANALYSIS_ENDPOINT", "https://gms.ssafy.io/v1/responses");
        RailwayDemoSafety.validate(env);
        env.setProperty("jg.stt.assemblyai.base-url", "https://other.invalid");
        assertThatThrownBy(() -> RailwayDemoSafety.validate(env)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void demoRequiresPrivateDatabaseAndRejectsPaidIntegrations() throws Exception {
        RailwayDemoSafety.validate(demo());
        for (String name : new String[]{"JG_ANALYSIS_API_KEY", "JG_STT_ASSEMBLYAI_API_KEY",
                "jg.stt.assemblyai.api-key", "jg.audio.bucket", "spring.datasource.url", "spring.flyway.url",
                "server.forward-headers-strategy", "RAILWAY_PUBLIC_DOMAIN", "server.servlet.session.cookie.secure",
                "jg.audio.verify", "jg.limits.enabled"}) {
            var env = demo();
            env.setProperty(name, "false");
            assertThatThrownBy(() -> RailwayDemoSafety.validate(env)).as(name).isInstanceOf(IllegalStateException.class);
        }
        var env = demo();
        env.setActiveProfiles("prod", "railway-demo");
        assertThatThrownBy(() -> RailwayDemoSafety.validate(env)).isInstanceOf(IllegalStateException.class);
    }
}
