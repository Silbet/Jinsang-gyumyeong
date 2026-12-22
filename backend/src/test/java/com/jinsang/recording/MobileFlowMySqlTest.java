package com.jinsang.recording;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 실서비스 자격 증명 없이 별도 JVM, 임시 TLS 인증서와 테스트 전용 DB로만 구동한다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"mysql-it", "worker-it"})
@EnabledIfEnvironmentVariable(named = "JG_BROWSER_IT", matches = "true")
class MobileFlowMySqlTest {
    @LocalServerPort int port;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        RecordingMySqlTest.database(registry);
        var tls = Path.of(System.getenv("JG_TEST_TLS"));
        registry.add("server.ssl.enabled", () -> true);
        registry.add("server.ssl.certificate", () -> tls.resolve("test.crt").toUri().toString());
        registry.add("server.ssl.certificate-private-key", () -> tls.resolve("test.key").toUri().toString());
        registry.add("server.servlet.session.cookie.secure", () -> true);
        registry.add("spring.web.resources.static-locations", () -> Path.of("../frontend/dist").toUri().toString());
        registry.add("jg.stt.assemblyai.base-url", () -> "https://127.0.0.1:19371");
        registry.add("jg.stt.assemblyai.api-key", () -> "local-test");
        registry.add("JG_ANALYSIS_ENDPOINT", () -> "https://127.0.0.1:19371/v1/chat/completions");
        registry.add("JG_ANALYSIS_API_KEY", () -> "local-test");
        registry.add("JG_ANALYSIS_MODEL", () -> "local-test");
    }

    @Test
    void mobileCaptureToPersistedResultOverHttps() throws Exception {
        var command = new ProcessBuilder("node", "../frontend/qa/mobile.cjs", Integer.toString(port));
        command.environment().remove("JG_MYSQL_IT_PASSWORD");
        var report = Files.createTempFile("synthetic-flow-", ".log");
        var process = command.redirectErrorStream(true).redirectOutput(report.toFile()).start();
        try {
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).isTrue();
            System.out.print(Files.readString(report));
            assertThat(process.exitValue()).isZero();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            Files.deleteIfExists(report);
        }
    }
}
