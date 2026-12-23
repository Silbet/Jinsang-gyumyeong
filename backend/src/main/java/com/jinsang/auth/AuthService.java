package com.jinsang.auth;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AuthService {
    static final int PASSWORD_MIN = 8;
    static final int PASSWORD_MAX = 32;
    static final int LOGIN_PASSWORD_MAX = 128;
    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9_+%'-]+(?:\\.[A-Za-z0-9_+%'-]+)*@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}"
                    + "[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+");
    private final AppUserRepository users;
    private final PasswordHasher hasher;

    AuthService(AppUserRepository users, PasswordHasher hasher) {
        this.users = users;
        this.hasher = hasher;
    }

    enum Signup {
        CREATED, INVALID_EMAIL, INVALID_PASSWORD, DUPLICATE_EMAIL
    }

    Signup signup(String submittedEmail, String password) {
        String email = normalizeEmail(submittedEmail);
        if (email == null) {
            return Signup.INVALID_EMAIL;
        }
        if (!validPassword(password)) {
            return Signup.INVALID_PASSWORD;
        }
        if (users.existsByEmail(email)) {
            return Signup.DUPLICATE_EMAIL;
        }
        try {
            users.saveAndFlush(new AppUser(email, hasher.encode(password)));
            return Signup.CREATED;
        } catch (DataIntegrityViolationException exception) {
            if (users.existsByEmail(email)) {
                return Signup.DUPLICATE_EMAIL;
            }
            throw exception;
        }
    }

    Optional<AppUser> login(String submittedEmail, String password) {
        String email = normalizeEmail(submittedEmail);
        if (password == null || password.isEmpty() || password.length() > LOGIN_PASSWORD_MAX) {
            return Optional.empty();
        }
        Optional<AppUser> candidate = email == null ? Optional.empty() : users.findByEmail(email);
        if (candidate.isEmpty()) {
            hasher.checkWithoutAccount(password);
            return Optional.empty();
        }
        AppUser user = candidate.get();
        return hasher.matches(password, user.passwordHash()) && user.active()
                ? Optional.of(user) : Optional.empty();
    }

    Optional<AppUser> activeUser(long id) {
        return users.findById(id).filter(AppUser::active);
    }

    enum PasswordChange {
        CHANGED, AUTH_REQUIRED, WRONG_CURRENT_PASSWORD, INVALID_PASSWORD, SAME_PASSWORD
    }

    @Transactional
    public PasswordChange changePassword(long memberId, String version, String current, String replacement) {
        var user = users.lockById(memberId).filter(AppUser::active);
        if (user.isEmpty() || !Objects.equals(version, PasswordHasher.version(user.get().passwordHash()))) {
            return PasswordChange.AUTH_REQUIRED;
        }
        var member = user.get();
        if (current == null || current.isEmpty() || current.length() > LOGIN_PASSWORD_MAX
                || !hasher.matches(current, member.passwordHash())) {
            return PasswordChange.WRONG_CURRENT_PASSWORD;
        }
        if (!validPassword(replacement)) {
            return PasswordChange.INVALID_PASSWORD;
        }
        if (current.equals(replacement)) {
            return PasswordChange.SAME_PASSWORD;
        }
        member.replacePasswordHash(hasher.encode(replacement));
        return PasswordChange.CHANGED;
    }

    static boolean validPassword(String password) {
        return password != null
                && password.length() >= PASSWORD_MIN
                && password.length() <= PASSWORD_MAX
                && password.chars().noneMatch(Character::isWhitespace)
                && password.chars().anyMatch(c -> c >= '0' && c <= '9')
                && password.chars().anyMatch(c -> c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z');
    }

    static String normalizeEmail(String email) {
        if (email == null || email.length() > 512) {
            return null;
        }
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        return normalized.length() <= 254 && normalized.indexOf('@') <= 64
                && EMAIL.matcher(normalized).matches() ? normalized : null;
    }
}
