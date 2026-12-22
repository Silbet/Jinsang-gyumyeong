package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.jinsang.testing.IsolatedTestDatabase;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("mysql-it")
@EnabledIfEnvironmentVariable(named = "JG_MYSQL_IT_PORT", matches = "(?s).*")
class AuthMySqlTest extends AuthContract {
    @Autowired AppUserRepository users;
    @Autowired SocialAccounts social;
    @Autowired WithdrawalService withdrawal;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    @Test
    void socialWithdrawalRequiresRecentLoginAndRollsBackTogether() {
        String subject = "it-" + UUID.randomUUID();
        var member = social.signInOrCreate("google", subject).orElseThrow();
        var login = new AuthController.LoginSession(member.id(), PasswordHasher.version(member.passwordHash()));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> withdrawal.withdraw(login, "", 0L))
                .hasMessage("RECENT_LOGIN_REQUIRED");
        assertThat(social.findLinked("google", subject)).isPresent();

        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            withdrawal.withdraw(login, "", System.currentTimeMillis());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE id=?",
                    Integer.class, member.id())).isZero();
            status.setRollbackOnly();
        });
        assertThat(social.findLinked("google", subject)).isPresent();
        withdrawal.withdraw(login, "", System.currentTimeMillis());
        assertThat(social.findLinked("google", subject)).isEmpty();
        assertThat(users.findById(member.id())).isEmpty();
    }

    @Test
    void v3StoresOnlyLinksAndPreservesOwnershipAcrossProviders() {
        String prefix = "it-" + UUID.randomUUID();
        var first = users.saveAndFlush(new AppUser(prefix + "+1@example.invalid", "fixture-hash-one"));
        var second = users.saveAndFlush(new AppUser(prefix + "+2@example.invalid", "fixture-hash-two"));
        var one = new AuthController.LoginSession(first.id(), PasswordHasher.version(first.passwordHash()));
        var two = new AuthController.LoginSession(second.id(), PasswordHasher.version(second.passwordHash()));
        assertThat(social.link("google", prefix, one)).isTrue();
        assertThat(social.link("google", prefix, two)).isFalse();
        assertThat(social.link("naver", prefix, two)).isTrue();
        assertThat(social.findLinked("google", prefix).orElseThrow().id()).isEqualTo(first.id());
        assertThat(social.findLinked("naver", prefix).orElseThrow().id()).isEqualTo(second.id());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version = '3'",
                Integer.class)).isEqualTo(1);
    }

    @DynamicPropertySource
    static void configureMySql(DynamicPropertyRegistry registry) {
        String port = System.getenv("JG_MYSQL_IT_PORT");
        String user = System.getenv("JG_MYSQL_IT_USER");
        String password = System.getenv("JG_MYSQL_IT_PASSWORD");
        if (port == null || !port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535
                || user == null || user.isBlank() || "root".equalsIgnoreCase(user.trim())
                || password == null || password.isBlank()) {
            throw new IllegalStateException("Use valid isolated MySQL test settings and a non-root test user");
        }
        IsolatedTestDatabase.pin(registry, "jdbc:mysql://127.0.0.1:" + port
                + "/jinsang_it?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                + "&connectTimeout=3000&socketTimeout=5000",
                user, password, "jinsang_it", "classpath:db/migration,classpath:db/mysql", "validate");
    }
}
