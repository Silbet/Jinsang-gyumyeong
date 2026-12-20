package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PasswordResetSmtpConfigurationTest {
    private static final String MODE = "jg.auth.reset.mail.";
    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(PasswordResetSmtpConfiguration.class);

    @Test
    void defaultDoesNotCreateSender() {
        runner.run(context -> assertThat(context).doesNotHaveBean(PasswordResetDelivery.class));
    }

    @Test
    void localDotEnvPropertyNamesActivateSenderThroughActualYaml() throws Exception {
        var yaml = new org.springframework.boot.env.YamlPropertySourceLoader().load("local-config",
                new org.springframework.core.io.ClassPathResource("application-local.yml"));
        var local = runner.withInitializer(context -> yaml.forEach(
                context.getEnvironment().getPropertySources()::addLast));
        local.withPropertyValues("JG_AUTH_RESET_MAIL_ENABLED=false")
                .run(context -> assertThat(context).doesNotHaveBean(PasswordResetDelivery.class));
        local.withPropertyValues("JG_AUTH_RESET_MAIL_ENABLED=true",
                "JG_AUTH_RESET_BASE_URL=http://127.0.0.1:5173",
                "JG_AUTH_RESET_MAIL_HOST=127.0.0.1", "JG_AUTH_RESET_MAIL_PORT=1025",
                "JG_AUTH_RESET_MAIL_SECURITY=local", "JG_AUTH_RESET_MAIL_FROM=sender@example.invalid")
                .run(context -> assertThat(context).hasSingleBean(PasswordResetDelivery.class));
    }

    @Test
    void incompleteOrUnsafeConfigurationFailsWithoutConnecting() {
        runner.withPropertyValues(MODE + "enabled=true").run(context ->
                assertThat(context.getStartupFailure()).hasRootCauseMessage(
                        "Missing password reset SMTP setting: jg.auth.reset.base-url"));
        properties("smtp.example.invalid", 2525, "local").run(context ->
                assertThat(context.getStartupFailure()).hasRootCauseMessage(
                        "Local password reset SMTP requires a loopback IP"));
        properties("smtp.example.invalid", 587, "starttls").run(context ->
                assertThat(context.getStartupFailure()).hasRootCauseMessage(
                        "Missing password reset SMTP setting: " + MODE + "username"));
    }

    @Test
    void loopbackSmtpReceivesPlainTextResetMessage() throws Exception {
        ServerSocket socket = null;
        try {
            socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        } catch (SocketException denied) {
            assumeTrue(false, "Loopback sockets unavailable in this runtime");
        }
        var worker = Executors.newSingleThreadExecutor();
        try (var server = socket) {
            server.setSoTimeout(6000);
            var captured = worker.submit(() -> capture(server));
            properties("127.0.0.1", server.getLocalPort(), "local").run(context -> {
                assertThat(context).hasSingleBean(PasswordResetDelivery.class);
                context.getBean(PasswordResetDelivery.class).send("fixture@example.invalid",
                        "http://127.0.0.1:5173/#reset=fixture-token");
            });
            List<String> lines = captured.get(7, TimeUnit.SECONDS);
            assertThat(lines).anyMatch(line -> line.equalsIgnoreCase("MAIL FROM:<sender@example.invalid>"));
            assertThat(lines).anyMatch(line -> line.equalsIgnoreCase("RCPT TO:<fixture@example.invalid>"));
            int body = lines.indexOf("DATA") + 1;
            assertThat(body).isPositive();
            var wire = String.join("\r\n", lines.subList(body, lines.indexOf(".")));
            var message = new MimeMessage(Session.getInstance(new Properties()),
                    new ByteArrayInputStream(wire.getBytes(StandardCharsets.US_ASCII)));
            assertThat(message.isMimeType("text/plain")).isTrue();
            assertThat(message.getSubject()).isEqualTo("[진상규명] 비밀번호 재설정 안내");
            assertThat((String) message.getContent()).contains("http://127.0.0.1:5173/#reset=fixture-token");
        } finally {
            worker.shutdownNow();
        }
    }

    private ApplicationContextRunner properties(String host, int port, String security) {
        return runner.withPropertyValues(
                "jg.auth.reset.base-url=http://127.0.0.1:5173",
                MODE + "enabled=true", MODE + "host=" + host, MODE + "port=" + port,
                MODE + "security=" + security, MODE + "from=sender@example.invalid");
    }

    private static List<String> capture(ServerSocket server) throws Exception {
        var lines = new ArrayList<String>();
        try (var client = server.accept();
                var reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                var writer = new BufferedWriter(new OutputStreamWriter(client.getOutputStream(), StandardCharsets.US_ASCII))) {
            client.setSoTimeout(5000);
            reply(writer, "220 test SMTP");
            boolean data = false;
            for (String line; (line = reader.readLine()) != null;) {
                lines.add(line);
                if (data && line.equals(".")) {
                    reply(writer, "250 accepted for fixture");
                    data = false;
                } else if (!data && line.equals("DATA")) {
                    reply(writer, "354 send data");
                    data = true;
                } else if (!data && line.equals("QUIT")) {
                    reply(writer, "221 bye");
                    break;
                } else if (!data) {
                    reply(writer, "250 OK");
                }
            }
        }
        return lines;
    }

    private static void reply(BufferedWriter writer, String line) throws Exception {
        writer.write(line + "\r\n");
        writer.flush();
    }
}
