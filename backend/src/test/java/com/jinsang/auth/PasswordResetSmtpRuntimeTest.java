package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.jinsang.testing.IsolatedTestDatabase;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@ActiveProfiles("test")
class PasswordResetSmtpRuntimeTest {
    private static final ServerSocket SMTP = openSink();
    private static final String EMAIL = "test-reset@example.invalid";
    private static final String BEFORE = "OldFixture740";
    private static final String AFTER = "NewFixture751";

    @LocalServerPort int port;
    @Autowired JdbcTemplate db;

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) {
        IsolatedTestDatabase.pin(registry,
                "jdbc:h2:mem:jinsang_smtp_runtime;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "", "public", "classpath:db/migration", "none");
        registry.add("jg.auth.reset.base-url", () -> "http://127.0.0.1:5173");
        registry.add("jg.auth.reset.mail.enabled", () -> "true");
        registry.add("jg.auth.reset.mail.host", () -> "127.0.0.1");
        registry.add("jg.auth.reset.mail.port", SMTP::getLocalPort);
        registry.add("jg.auth.reset.mail.security", () -> "local");
        registry.add("jg.auth.reset.mail.from", () -> "sender@example.invalid");
    }

    @AfterAll
    static void closeSink() throws IOException {
        SMTP.close();
    }

    @Test
    void passwordResetLinkTravelsOverSmtpAndCompletesOverHttp() throws Exception {
        db.execute("CREATE TABLE app_user (id BIGINT AUTO_INCREMENT PRIMARY KEY, email VARCHAR(254) NOT NULL UNIQUE,"
                + " password_hash VARCHAR(255) NOT NULL, status VARCHAR(16) NOT NULL)");
        db.execute("CREATE TABLE password_reset (member_id BIGINT PRIMARY KEY, token_digest VARCHAR(64) NOT NULL UNIQUE,"
                + " password_version VARCHAR(64) NOT NULL, issued_at_ms BIGINT NOT NULL, expires_at_ms BIGINT NOT NULL)");
        var cookieClient = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
        String oldCredentials = "{\"email\":\"" + EMAIL + "\",\"password\":\"" + BEFORE + "\"}";
        expect(cookieClient, 201, "POST", "/members", oldCredentials);
        expect(cookieClient, 200, "POST", "/sessions", oldCredentials);
        var worker = Executors.newSingleThreadExecutor();
        try {
            var captured = worker.submit(PasswordResetSmtpRuntimeTest::readMessage);
            expect(cookieClient, 202, "POST", "/password-resets", "{\"email\":\"" + EMAIL + "\"}");
            var msg = captured.get(8, TimeUnit.SECONDS);
            assertThat(msg.getAllRecipients()[0].toString()).isEqualTo(EMAIL);
            String body = msg.getContent().toString();
            var found = Pattern.compile("http://127\\.0\\.0\\.1:5173/#reset=([A-Za-z0-9_-]{43})").matcher(body);
            assertThat(found.find()).isTrue();
            String change = "{\"token\":\"" + found.group(1) + "\",\"newPassword\":\"" + AFTER + "\"}";
            var recoveryClient = HttpClient.newHttpClient();
            expect(recoveryClient, 204, "POST", "/password-resets/complete", change);
            expect(recoveryClient, 400, "POST", "/password-resets/complete", change);
            expect(cookieClient, 401, "GET", "/sessions/current", null);
            expect(cookieClient, 200, "POST", "/sessions", oldCredentials.replace(BEFORE, AFTER));
        } finally {
            worker.shutdownNow();
        }
    }

    private void expect(HttpClient client, int status, String method, String path, String body) throws Exception {
        String base = "http://127.0.0.1:" + port;
        var req = HttpRequest.newBuilder(URI.create(base + "/api/v1" + path))
                .header("Origin", base).header("X-Jinsang-Request", "1")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) req.header("Content-Type", "application/json");
        var response = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(method + " " + path).isEqualTo(status);
    }

    private static ServerSocket openSink() {
        try {
            var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
            server.setSoTimeout(6000);
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("Loopback SMTP fixture unavailable", e);
        }
    }

    private static MimeMessage readMessage() throws Exception {
        try (var socket = SMTP.accept();
             var input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
             var output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.US_ASCII))) {
            socket.setSoTimeout(5000);
            reply(output, "220 local test SMTP");
            boolean readingBody = false;
            var content = new StringBuilder();
            for (String line; (line = input.readLine()) != null;) {
                if (readingBody && line.equals(".")) {
                    reply(output, "250 captured");
                    return new MimeMessage(Session.getInstance(new Properties()),
                            new ByteArrayInputStream(content.toString().getBytes(StandardCharsets.US_ASCII)));
                }
                if (readingBody) content.append(line.startsWith("..") ? line.substring(1) : line).append("\r\n");
                else if (line.equals("DATA")) { readingBody = true; reply(output, "354 end with dot"); }
                else reply(output, "250 OK");
            }
            throw new EOFException("SMTP message not captured");
        }
    }

    private static void reply(BufferedWriter output, String line) throws IOException {
        output.write(line + "\r\n");
        output.flush();
    }
}
