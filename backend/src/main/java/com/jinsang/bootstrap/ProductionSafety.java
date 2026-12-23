package com.jinsang.bootstrap;

import java.util.Arrays;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

public final class ProductionSafety implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        validate(context.getEnvironment());
    }

    private static boolean dns(String host) {
        return host != null && host.length() <= 253 && host.matches(
                "(?i)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")
                && !host.toLowerCase(java.util.Locale.ROOT).endsWith(".localhost");
    }

    private static boolean endpoint(String value) {
        try {
            var uri = java.net.URI.create(value);
            return "https".equals(uri.getScheme()) && dns(uri.getHost()) && uri.getUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && uri.getPort() != 0 && uri.getPort() <= 65535;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static void validate(Environment env) {
        String host = env.getRequiredProperty("JG_DB_HOST");
        String url = env.getRequiredProperty("spring.datasource.url");
        if (!Arrays.equals(env.getActiveProfiles(), new String[]{"prod"})
                || !dns(host) || !dns(env.getProperty("JG_DOMAIN"))
                || !endpoint(env.getRequiredProperty("JG_ANALYSIS_ENDPOINT"))
                || !"https://api.assemblyai.com".equals(env.getProperty("jg.stt.assemblyai.base-url"))
                || !"validate".equals(env.getProperty("spring.jpa.hibernate.ddl-auto"))
                || !"never".equals(env.getProperty("spring.sql.init.mode"))
                || !"true".equals(env.getProperty("spring.flyway.clean-disabled"))
                || !"true".equals(env.getProperty("spring.flyway.enabled"))
                || !"true".equals(env.getProperty("jg.audio.verify"))
                || !"true".equals(env.getProperty("jg.limits.enabled"))
                || !env.getRequiredProperty("JG_AUDIO_BUCKET").equals(env.getProperty("jg.audio.bucket"))
                || !env.getRequiredProperty("JG_AUDIO_REGION").equals(env.getProperty("jg.audio.region"))
                || env.containsProperty("spring.datasource.hikari.jdbc-url")
                || env.containsProperty("spring.datasource.hikari.data-source-class-name")
                || env.containsProperty("spring.datasource.jndi-name")
                || !url.equals("jdbc:mysql://" + host + ":3306/jinsang_prod?sslMode=VERIFY_IDENTITY"
                        + "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=5000"
                        + "&socketTimeout=45000&rewriteBatchedStatements=true")
                || !"jinsang_service".equals(env.getProperty("spring.datasource.username"))
                || env.containsProperty("spring.flyway.url") || env.containsProperty("spring.flyway.user")
                || !"true".equals(env.getProperty("server.ssl.enabled"))
                || !"true".equals(env.getProperty("server.servlet.session.cookie.secure"))
                || !"none".equals(env.getProperty("server.forward-headers-strategy"))) {
            throw new IllegalStateException("Invalid production profile, transport or database settings");
        }
        for (var name : new String[]{"spring.datasource.password", "jg.stt.assemblyai.api-key",
                "JG_ANALYSIS_API_KEY", "JG_ANALYSIS_MODEL", "JG_AUDIO_REGION", "JG_AUDIO_BUCKET"}) {
            if (env.getRequiredProperty(name).isBlank()) throw new IllegalStateException("Missing " + name);
        }
    }
}
