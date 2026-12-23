package com.jinsang.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.stereotype.Component;

@Component
class PasswordHasher {
    private static final String FORMAT = "pbkdf2-sha256";
    private static final int MIN_ITERATIONS = 600_000;
    private static final int MAX_ITERATIONS = 1_200_000;
    private static final int ITERATIONS = MIN_ITERATIONS;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash = encode("dummy-unassigned-1");

    String encode(String password) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        var base64 = Base64.getEncoder().withoutPadding();
        return FORMAT + "$" + ITERATIONS + "$" + base64.encodeToString(salt) + "$"
                + base64.encodeToString(derive(password, salt, ITERATIONS));
    }

    boolean matches(String password, String encoded) {
        try {
            String[] fields = encoded.split("\\$", -1);
            if (fields.length != 4 || !FORMAT.equals(fields[0])) {
                return false;
            }
            int iterations = Integer.parseInt(fields[1]);
            var base64 = Base64.getDecoder();
            byte[] salt = base64.decode(fields[2]);
            byte[] expected = base64.decode(fields[3]);
            if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS
                    || salt.length != SALT_BYTES || expected.length != HASH_BYTES) {
                return false;
            }
            return MessageDigest.isEqual(expected, derive(password, salt, iterations));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    void checkWithoutAccount(String password) {
        matches(password, dummyHash);
    }

    static String version(String encoded) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(encoded.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().withoutPadding().encodeToString(digest);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Session password version unavailable", exception);
        }
    }

    private byte[] derive(String password, byte[] salt, int iterations) {
        char[] characters = password.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(characters, salt, iterations, HASH_BYTES * 8);
        java.util.Arrays.fill(characters, '\0');
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Password derivation unavailable", exception);
        } finally {
            spec.clearPassword();
        }
    }
}
