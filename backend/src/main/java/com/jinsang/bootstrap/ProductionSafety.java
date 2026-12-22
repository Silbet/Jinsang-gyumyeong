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

    static void validate(Environment env) {
        String host = env.getRequiredProperty("JG_DB_HOST");
        String url = env.getRequiredProperty("spring.datasource.url");
        if (!Arrays.equals(env.getActiveProfiles(), new String[]{"prod"})
                || !host.matches("[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+")
                || !url.equals("jdbc:mysql://" + host + ":3306/jinsang_prod?sslMode=VERIFY_IDENTITY"
                        + "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=5000"
                        + "&socketTimeout=45000&rewriteBatchedStatements=true")
                || !"jinsang_service".equals(env.getProperty("spring.datasource.username"))
                || env.containsProperty("spring.flyway.url") || env.containsProperty("spring.flyway.user")
                || !"true".equals(env.getProperty("server.ssl.enabled"))
                || !"true".equals(env.getProperty("server.servlet.session.cookie.secure"))
                || !env.getRequiredProperty("JG_ANALYSIS_ENDPOINT").startsWith("https://")) {
            throw new IllegalStateException("Invalid production profile, transport or database settings");
        }
        for (var name : new String[]{"spring.datasource.password", "jg.stt.assemblyai.api-key",
                "JG_ANALYSIS_API_KEY", "JG_ANALYSIS_MODEL", "JG_AUDIO_REGION", "JG_AUDIO_BUCKET"}) {
            if (env.getRequiredProperty(name).isBlank()) throw new IllegalStateException("Missing " + name);
        }
    }
}
