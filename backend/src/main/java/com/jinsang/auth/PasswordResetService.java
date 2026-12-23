package com.jinsang.auth;

import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class PasswordResetService {
    private static final Logger LOG = LoggerFactory.getLogger(PasswordResetService.class);
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final long LIFETIME_MS = 15 * 60_000;
    private static final long COOLDOWN_MS = 60_000;
    private final SecureRandom random = new SecureRandom();
    // 대기열 크기 안에서만 주소를 보관하고 한 접속자가 전체 슬롯을 차지하지 않게 한다.
    private final Map<String, String> pending = new HashMap<>();
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(
            2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32));
    private final AppUserRepository users;
    private final PasswordHasher hasher;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final PasswordResetDelivery delivery;
    private final URI baseUrl;
    private final Clock clock = Clock.systemUTC();

    PasswordResetService(AppUserRepository users, PasswordHasher hasher, JdbcTemplate db,
            TransactionTemplate tx, ObjectProvider<PasswordResetDelivery> delivery,
            @Value("${jg.auth.reset.base-url:}") String baseUrl) {
        this.users = users;
        this.hasher = hasher;
        this.db = db;
        this.tx = tx;
        this.delivery = delivery.getIfAvailable();
        this.baseUrl = this.delivery == null ? null : parseBaseUrl(baseUrl);
    }

    boolean available() {
        return delivery != null && baseUrl != null;
    }

    synchronized boolean enqueue(String submittedEmail, String source) {
        if (!available()) return false;
        // Reply before lookup or delivery so registered and unknown accounts use the same response path.
        String email = AuthService.normalizeEmail(submittedEmail);
        if (email == null || pending.containsKey(email)) return true;
        if (java.util.Collections.frequency(pending.values(), source) >= 4) return false;
        pending.put(email, source);
        try {
            executor.execute(() -> {
                try {
                    issue(email);
                } finally {
                    release(email);
                }
            });
            return true;
        } catch (RejectedExecutionException ignored) {
            pending.remove(email);
            return false;
        }
    }

    private synchronized void release(String email) {
        pending.remove(email);
    }

    private record ResetRow(String digest, String version, long issuedAt, long expiresAt) {}
    private record Issued(long memberId, String version, ResetRow previous) {}

    private void issue(String email) {
        try {
            var candidate = users.findByEmail(email);
            if (candidate.isEmpty()) return;
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            String digest = digest(token);
            Issued issued = tx.execute(status -> {
                var locked = users.lockById(candidate.get().id()).filter(AppUser::active);
                if (locked.isEmpty() || !email.equals(locked.get().email())) return null;
                var member = locked.get();
                long now = clock.millis();
                String version = PasswordHasher.version(member.passwordHash());
                var rows = db.query("""
                        SELECT token_digest, password_version, issued_at_ms, expires_at_ms
                        FROM password_reset WHERE member_id = ?
                        """, (rs, rowNum) -> new ResetRow(rs.getString("token_digest"),
                        rs.getString("password_version"), rs.getLong("issued_at_ms"),
                        rs.getLong("expires_at_ms")), member.id());
                ResetRow previous = rows.isEmpty() ? null : rows.get(0);
                if (previous != null && previous.version().equals(version)
                        && previous.issuedAt() > now - COOLDOWN_MS) return null;
                db.update("DELETE FROM password_reset WHERE member_id = ?", member.id());
                db.update("""
                        INSERT INTO password_reset
                          (member_id, token_digest, password_version, issued_at_ms, expires_at_ms)
                        VALUES (?, ?, ?, ?, ?)
                        """, member.id(), digest, version, now, now + LIFETIME_MS);
                return new Issued(member.id(), version, previous);
            });
            if (issued != null) {
                try {
                    delivery.send(email, baseUrl.resolve("/#reset=" + token).toASCIIString());
                } catch (RuntimeException deliveryFailure) {
                    undoFailedDelivery(issued, digest);
                    throw deliveryFailure;
                }
            }
        } catch (RuntimeException ignored) {
            // No recipient, exception message, token or request body is logged.
            LOG.warn("Password reset delivery could not complete");
        }
    }

    private void undoFailedDelivery(Issued issued, String failedDigest) {
        tx.executeWithoutResult(status -> {
            var member = users.lockById(issued.memberId()).filter(AppUser::active);
            ResetRow previous = issued.previous();
            if (member.isPresent() && previous != null && previous.expiresAt() > clock.millis()
                    && issued.version().equals(previous.version())
                    && issued.version().equals(PasswordHasher.version(member.get().passwordHash()))) {
                db.update("""
                        UPDATE password_reset
                        SET token_digest = ?, password_version = ?, issued_at_ms = ?, expires_at_ms = ?
                        WHERE member_id = ? AND token_digest = ?
                        """, previous.digest(), previous.version(), previous.issuedAt(), previous.expiresAt(),
                        issued.memberId(), failedDigest);
            } else {
                db.update("DELETE FROM password_reset WHERE member_id = ? AND token_digest = ?",
                        issued.memberId(), failedDigest);
            }
        });
    }

    enum Result { CHANGED, INVALID_LINK, INVALID_PASSWORD }

    Result reset(String token, String newPassword) {
        if (!AuthService.validPassword(newPassword)) return Result.INVALID_PASSWORD;
        if (token == null || !TOKEN.matcher(token).matches()) return Result.INVALID_LINK;
        String digest = digest(token);
        return tx.execute(status -> {
            var ids = db.queryForList("SELECT member_id FROM password_reset WHERE token_digest = ?",
                    Long.class, digest);
            if (ids.isEmpty()) return Result.INVALID_LINK;
            var user = users.lockById(ids.get(0)).filter(AppUser::active);
            if (user.isEmpty()) return Result.INVALID_LINK;
            var member = user.get();
            // Same member lock serializes issue, reset, and ordinary password change. The conditional
            // delete consumes the exact current token; it rolls back with the password update.
            int consumed = db.update("""
                    DELETE FROM password_reset
                    WHERE member_id = ? AND token_digest = ? AND password_version = ? AND expires_at_ms > ?
                    """, member.id(), digest, PasswordHasher.version(member.passwordHash()), clock.millis());
            if (consumed != 1) return Result.INVALID_LINK;
            member.replacePasswordHash(hasher.encode(newPassword));
            return Result.CHANGED;
        });
    }

    @PreDestroy
    void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static URI parseBaseUrl(String value) {
        if (value.isBlank()) return null;
        URI uri = URI.create(value);
        String host = uri.getHost();
        if (host == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))
                || !("https".equals(uri.getScheme())
                    || "http".equals(uri.getScheme()) && ("localhost".equals(host) || "127.0.0.1".equals(host)))) {
            throw new IllegalArgumentException("Invalid password reset base URL");
        }
        return uri;
    }
}
