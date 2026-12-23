package com.jinsang.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

class ProductionComposeTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "GITHUB_ACTIONS", matches = "true")
    void parsesDeploymentWithoutStartingAnyContainers() throws Exception {
        var builder = new ProcessBuilder("docker", "compose", "-f", "../deploy/compose.yaml", "config", "-q")
                .inheritIO();
        for (String key : new String[]{"JG_DOMAIN", "JG_DB_HOST", "JG_ANALYSIS_ENDPOINT",
                "JG_ANALYSIS_MODEL", "JG_AUDIO_REGION", "JG_AUDIO_BUCKET"}) {
            builder.environment().put(key, "synthetic.invalid");
        }
        builder.environment().put("JG_SECRET_DIR", "/tmp/test-secrets");
        builder.environment().put("JG_TLS_DIR", "/tmp/test-tls");
        Process process = builder.start();
        try {
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isZero();
        } finally {
            process.destroyForcibly();
        }
    }
}
