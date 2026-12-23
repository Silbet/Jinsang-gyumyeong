package com.jinsang.auth;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SocialAccounts {
    static final Set<String> PROVIDERS = Set.of("google", "kakao", "naver");
    private final AppUserRepository users;
    private final SocialIdentityRepository identities;
    private final PasswordHasher hasher;

    SocialAccounts(AppUserRepository users, SocialIdentityRepository identities, PasswordHasher hasher) {
        this.users = users;
        this.identities = identities;
        this.hasher = hasher;
    }

    Optional<AppUser> confirmLocalPassword(AuthController.LoginSession owner, String password) {
        if (owner == null || password == null || password.isEmpty() || password.length() > AuthService.LOGIN_PASSWORD_MAX) {
            return Optional.empty();
        }
        return users.findById(owner.memberId()).filter(AppUser::active)
                .filter(user -> owner.passwordVersion().equals(PasswordHasher.version(user.passwordHash())))
                .filter(user -> hasher.matches(password, user.passwordHash()));
    }

    Optional<AppUser> findLinked(String provider, String subject) {
        if (!validIdentity(provider, subject)) return Optional.empty();
        return identities.findByProviderAndSubject(provider, subject)
                .flatMap(identity -> users.findById(identity.ownerId())).filter(AppUser::active);
    }

    @Transactional
    public Optional<AppUser> signInOrCreate(String provider, String subject) {
        if (!validIdentity(provider, subject)) return Optional.empty();
        var existing = identities.findByProviderAndSubject(provider, subject);
        if (existing.isPresent()) {
            return users.findById(existing.get().ownerId()).filter(AppUser::active);
        }
        // No provider email is read or used to match members. This sentinel is not a password hash.
        var member = users.saveAndFlush(new AppUser(null, "!social-only"));
        identities.saveAndFlush(new SocialIdentity(provider, subject, member.id()));
        return Optional.of(member);
    }

    @Transactional
    public boolean link(String provider, String subject, AuthController.LoginSession owner) {
        if (owner == null || !validIdentity(provider, subject)) return false;
        var member = users.lockById(owner.memberId()).filter(AppUser::active)
                .filter(user -> owner.passwordVersion().equals(PasswordHasher.version(user.passwordHash())));
        if (member.isEmpty()) return false;
        var owned = identities.findByMemberIdAndProvider(owner.memberId(), provider);
        if (owned.isPresent()) return owned.get().subject().equals(subject);
        if (identities.findByProviderAndSubject(provider, subject).isPresent()) return false;
        identities.saveAndFlush(new SocialIdentity(provider, subject, owner.memberId()));
        return true;
    }

    enum UnlinkResult {
        UNLINKED, AUTH_REQUIRED, NOT_LINKED, LAST_LOGIN_METHOD
    }

    List<String> linkedProviders(long memberId) {
        return identities.findByMemberId(memberId).stream()
                .map(SocialIdentity::provider)
                .distinct()
                .sorted()
                .toList();
    }

    @Transactional
    public UnlinkResult unlink(String provider, AuthController.LoginSession owner) {
        if (owner == null) {
            return UnlinkResult.AUTH_REQUIRED;
        }
        if (provider == null || !PROVIDERS.contains(provider)) {
            return UnlinkResult.NOT_LINKED;
        }
        var member = users.lockById(owner.memberId()).filter(AppUser::active)
                .filter(user -> owner.passwordVersion().equals(PasswordHasher.version(user.passwordHash())));
        if (member.isEmpty()) {
            return UnlinkResult.AUTH_REQUIRED;
        }
        List<SocialIdentity> linked = identities.findByMemberId(owner.memberId());
        Optional<SocialIdentity> target = linked.stream()
                .filter(item -> provider.equals(item.provider()))
                .findFirst();
        if (target.isEmpty()) {
            return UnlinkResult.NOT_LINKED;
        }
        if (member.get().email() == null && linked.size() <= 1) {
            return UnlinkResult.LAST_LOGIN_METHOD;
        }
        identities.delete(target.get());
        return UnlinkResult.UNLINKED;
    }

    static boolean validIdentity(String provider, String subject) {
        return provider != null && PROVIDERS.contains(provider) && subject != null
                && subject.matches("[A-Za-z0-9_-]{1,255}");
    }
}
