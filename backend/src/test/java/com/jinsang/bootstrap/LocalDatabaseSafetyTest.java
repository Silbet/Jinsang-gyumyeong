package com.jinsang.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

class LocalDatabaseSafetyTest {

    private static final String SETTINGS = "jinsangLocalDatabaseSettings";
    private static final String SAMPLE = "synthetic-password_7";

    @Test
    void ordinaryDefaultsBuildOneLazyPoolAndFlywayUsesTheSameFixedTarget() {
        try (var context = context(validEnv())) {
            new LocalDatabaseSafety().initialize(context);
            var settings = context.getBeanFactory().getBean(SETTINGS, LocalDatabaseSafety.Settings.class);
            var config = new LocalDatabaseConfiguration();
            try (var dataSource = config.dataSource(settings)) {
                assertThat(dataSource.getJdbcUrl()).isEqualTo("jdbc:mysql://127.0.0.1:3307/jinsang_dev"
                        + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                        + "&connectTimeout=3000&socketTimeout=45000&rewriteBatchedStatements=true");
                assertThat(dataSource.getUsername()).isEqualTo("jinsang_app");
                assertThat(dataSource.getCatalog()).isNull();
                assertThat(dataSource.getSchema()).isNull();
                assertThat(dataSource.getConnectionInitSql()).isNull();
                var flyway = config.flyway(dataSource).getConfiguration();
                assertThat(flyway.getDataSource()).isSameAs(dataSource);
                assertThat(flyway.getDefaultSchema()).isEqualTo("jinsang_dev");
                assertThat(flyway.getSchemas()).containsExactly("jinsang_dev");
                assertThat(flyway.isCreateSchemas()).isFalse();
                assertThat(flyway.isCleanDisabled()).isTrue();
                assertThat(dataSource.getHikariPoolMXBean()).isNull();
                assertThat(context.getEnvironment().getProperty("spring.sql.init.mode")).isEqualTo("never");
                assertThat(settings.toString()).doesNotContain(SAMPLE);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"synthetic-password_7", "'synthetic-password_7'", "\"synthetic-password_7\""})
    void acceptsAValidPrivatePortAndSafeQuotedOrUnquotedPassword(String input) {
        var env = validEnv().withProperty("DB_PORT", "43307").withProperty("DB_PASSWORD", input);
        env.setActiveProfiles("local");
        try (var context = context(env)) {
            new LocalDatabaseSafety().initialize(context);
            var settings = context.getBeanFactory().getBean(SETTINGS, LocalDatabaseSafety.Settings.class);
            assertThat(settings.jdbcUrl()).startsWith("jdbc:mysql://127.0.0.1:43307/jinsang_dev?");
            assertThat(settings.password()).isEqualTo(SAMPLE);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring.datasource.url", "spring.datasource.jndi-name", "spring.datasource.type",
            "spring.datasource.hikari.jdbc-url", "spring.datasource.hikari.catalog", "spring.datasource.hikari.schema",
            "spring.datasource.hikari.connection-init-sql", "spring.datasource.hikari.data-source-class-name",
            "spring.datasource.hikari.data-source-properties.server-name", "spring.flyway.enabled", "spring.flyway.url",
            "spring.flyway.user", "spring.flyway.default-schema", "spring.flyway.schemas[0]",
            "spring.flyway.init-sqls[0]", "spring.jpa.properties.hibernate.default_catalog",
            "spring.sql.init.mode", "spring.jta.enabled", "hibernate.connection.url"})
    void refusesExternallySuppliedDatabaseConfigurationWithoutReportingItsValue(String property) {
        assertBlocked(validEnv().withProperty(property, SAMPLE), "Remove external");
    }

    @ParameterizedTest
    @ValueSource(strings = {"SPRING_DATASOURCE_HIKARI_JDBCURL", "SPRING_DATASOURCE_HIKARI_CATALOG",
            "SPRING_DATASOURCE_HIKARI_CONNECTIONINITSQL", "SPRING_FLYWAY_DEFAULTSCHEMA", "SPRING_FLYWAY_SCHEMAS_0"})
    void recognizesRelaxedEnvironmentVariableNames(String key) {
        var env = validEnv();
        env.getPropertySources().addFirst(new SystemEnvironmentPropertySource("synthetic-systemEnvironment", Map.of(key, SAMPLE)));
        assertBlocked(env, "Remove external");
    }

    @ParameterizedTest
    @CsvSource({"DB_NAME, a_different_schema", "DB_USERNAME, root", "DB_PORT, 0", "DB_PORT, 65536",
            "DB_PORT, 3306", "DB_PORT, 3307x", "DB_PORT, ''", "DB_PASSWORD, ''", "DB_PASSWORD, password with spaces"})
    void validatesRepositoryIdentityPortAndPasswordBeforeConstructingSettings(String key, String value) {
        assertBlocked(validEnv().withProperty(key, value), "Local database startup blocked");
    }

    @Test
    void incompleteProjectEnvironmentCannotStart() {
        var env = new MockEnvironment();
        env.setDefaultProfiles("local");
        assertBlocked(env, "project .env");
    }

    @ParameterizedTest
    @ValueSource(strings = {"mysql-it", "test", "staging"})
    void ordinaryLauncherRejectsUnsupportedProfilesIncludingTestProfiles(String profile) {
        var env = validEnv();
        env.setActiveProfiles(profile);
        assertBlocked(env, "only the local profile");
    }

    @Test
    void doesNotSilentlyAllowAnExtraProfile() {
        var env = validEnv();
        env.setActiveProfiles("local", "staging");
        assertBlocked(env, "only the local profile");
    }

    private static MockEnvironment validEnv() {
        var env = new MockEnvironment().withProperty("DB_NAME", "jinsang_dev")
                .withProperty("DB_USERNAME", "jinsang_app").withProperty("DB_PASSWORD", SAMPLE);
        env.setDefaultProfiles("local");
        return env;
    }

    private static GenericApplicationContext context(MockEnvironment env) {
        var context = new GenericApplicationContext();
        context.setEnvironment(env);
        return context;
    }

    private static void assertBlocked(MockEnvironment env, String message) {
        try (var context = context(env)) {
            assertThatIllegalStateException().isThrownBy(() -> new LocalDatabaseSafety().initialize(context))
                    .withMessageContaining(message).withMessageNotContaining(SAMPLE);
            assertThat(context.getBeanFactory().containsSingleton(SETTINGS)).isFalse();
        }
    }
}
