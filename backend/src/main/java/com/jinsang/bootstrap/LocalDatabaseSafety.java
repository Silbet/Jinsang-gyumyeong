package com.jinsang.bootstrap;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.source.ConfigurationPropertyName;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.context.properties.source.IterableConfigurationPropertySource;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** Applies only to the ordinary app launcher, before Spring creates a database bean. */
public final class LocalDatabaseSafety implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    static final String DATABASE = "jinsang_dev";
    static final String USERNAME = "jinsang_app";
    static final List<String> LOCATIONS = List.of("classpath:db/migration", "classpath:db/mysql");

    private static final List<ConfigurationPropertyName> MANAGED_PREFIXES = List.of(
            "spring.datasource", "spring.flyway", "spring.jpa", "spring.jta", "spring.sql.init",
            "hibernate", "jakarta.persistence.jdbc", "javax.persistence.jdbc")
            .stream().map(ConfigurationPropertyName::of).toList();

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        ConfigurableEnvironment env = context.getEnvironment();
        String[] active = env.getActiveProfiles();
        String[] effective = active.length == 0 ? env.getDefaultProfiles() : active;
        if (effective.length != 1 || !"local".equals(effective[0])) {
            throw blocked("The application launcher supports only the local profile. Run tests with the Maven wrapper.");
        }

        for (var source : ConfigurationPropertySources.get(env)) {
            if (source instanceof IterableConfigurationPropertySource iterable) {
                for (ConfigurationPropertyName name : iterable) {
                    for (ConfigurationPropertyName prefix : MANAGED_PREFIXES) {
                        if (prefix.equals(name) || prefix.isAncestorOf(name)) {
                            throw blocked("Remove external " + prefix + " settings; local DB configuration uses DB_* only.");
                        }
                    }
                }
            }
        }

        if (!DATABASE.equals(read(env, "DB_NAME")) || !USERNAME.equals(read(env, "DB_USERNAME"))) {
            throw blocked("Set DB_NAME=jinsang_dev and DB_USERNAME=jinsang_app in the project .env.");
        }
        String rawPort = read(env, "DB_PORT");
        int port = 3307;
        if (rawPort != null) {
            if (!rawPort.matches("[1-9][0-9]{0,4}") || Integer.parseInt(rawPort) > 65535) {
                throw blocked("DB_PORT must be an integer from 1 to 65535.");
            }
            port = Integer.parseInt(rawPort);
        }
        if (port == 3306) {
            throw blocked("Host port 3306 is reserved for the PC's MySQL. Use 3307 or another unused port.");
        }
        String password = read(env, "DB_PASSWORD");
        if (password == null || !password.matches("[A-Za-z0-9._!@%+=:-]+")) {
            throw blocked("Set a valid DB_PASSWORD in the project .env. Use node scripts/init.mjs for a new .env.");
        }

        env.getPropertySources().addFirst(new MapPropertySource("jinsangLocalDatabaseSafety", Map.of(
                "spring.sql.init.mode", "never",
                "spring.jta.enabled", false,
                "spring.jpa.open-in-view", false,
                "spring.jpa.hibernate.ddl-auto", "validate",
                "spring.jpa.properties.hibernate.type.java_time_use_direct_jdbc", true)));
        context.getBeanFactory().registerSingleton("jinsangLocalDatabaseSettings", new Settings(port, password));
    }

    private static String read(ConfigurableEnvironment env, String key) {
        final String value;
        try {
            value = env.getProperty(key);
        } catch (IllegalArgumentException ex) {
            throw blocked("Could not read " + key + ". Check the project .env.");
        }
        if (value != null && value.length() >= 2) {
            char first = value.charAt(0);
            if ((first == '\'' || first == '"') && value.charAt(value.length() - 1) == first) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private static IllegalStateException blocked(String explanation) {
        return new IllegalStateException("Local database startup blocked: " + explanation);
    }

    // Deliberately not a record: a generated toString() would include the password.
    static final class Settings {
        private final int port;
        private final String password;

        private Settings(int port, String password) {
            this.port = port;
            this.password = password;
        }

        String jdbcUrl() {
            return "jdbc:mysql://127.0.0.1:" + port + "/" + DATABASE
                    + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
                    + "&connectTimeout=3000&socketTimeout=45000&rewriteBatchedStatements=true";
        }

        String password() {
            return password;
        }
    }
}
