package com.jinsang.bootstrap;

import com.jinsang.transcript.stt.AssemblyAiProperties;
import java.net.URI;
import java.util.Arrays;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

public final class RailwayDemoSafety implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    private static final String URL = "jdbc:mysql://mysql.railway.internal:3306/jinsang_demo?sslMode=REQUIRED"
            + "&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=5000&socketTimeout=45000";

    @Override
    public void initialize(ConfigurableApplicationContext context) {
        validate(context.getEnvironment());
    }

    static void validate(Environment env) {
        if (!Arrays.equals(env.getActiveProfiles(), new String[]{"railway-demo"})
                || !URL.equals(env.getProperty("spring.datasource.url"))
                || !"jinsang_demo".equals(env.getProperty("spring.datasource.username"))
                || env.getRequiredProperty("spring.datasource.password").isBlank()
                || !env.getRequiredProperty("RAILWAY_PUBLIC_DOMAIN").matches("[a-z0-9-]+[.]up[.]railway[.]app")
                || !"validate".equals(env.getProperty("spring.jpa.hibernate.ddl-auto"))
                || !"never".equals(env.getProperty("spring.sql.init.mode"))
                || !"none".equals(env.getProperty("server.forward-headers-strategy"))) {
            throw new IllegalStateException("Invalid Railway demo configuration");
        }
        var binder = Binder.get(env);
        for (String flag : new String[]{"spring.flyway.clean-disabled", "spring.flyway.enabled",
                "server.servlet.session.cookie.secure", "jg.audio.verify", "jg.limits.enabled"}) {
            if (!binder.bind(flag, Boolean.class).orElse(false)) {
                throw new IllegalStateException("Required demo setting missing: " + flag);
            }
        }
        for (String key : new String[]{"spring.flyway.url", "spring.flyway.user", "spring.datasource.jndi-name",
                "spring.datasource.hikari.jdbc-url", "spring.datasource.hikari.data-source-class-name",
                "jg.audio.bucket", "jg.audio.region"}) {
            if (!binder.bind(key, String.class).orElse("").isBlank()) {
                throw new IllegalStateException("Unsupported demo setting: " + key);
            }
        }
        var stt = binder.bind("jg.stt.assemblyai", AssemblyAiProperties.class).orElseGet(AssemblyAiProperties::new);
        boolean enabled = "true".equals(env.getProperty("JG_DEMO_AI_ENABLED"));
        boolean analysis = !env.getProperty("JG_ANALYSIS_API_KEY", "").isBlank();
        if (enabled != stt.isConfigured() || enabled != analysis
                || !"https://api.assemblyai.com".equals(stt.getBaseUrl())
                || (enabled && (env.getProperty("JG_ANALYSIS_MODEL", "").isBlank()
                || !validEndpoint(env.getProperty("JG_ANALYSIS_ENDPOINT", ""))))) {
            throw new IllegalStateException("Check demo AI opt-in, provider settings and credentials");
        }
    }

    private static boolean validEndpoint(String value) {
        try {
            URI uri = URI.create(value);
            return "https".equals(uri.getScheme()) && "gms.ssafy.io".equals(uri.getHost())
                    && uri.getPort() == -1 && uri.getUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null && (uri.getPath().endsWith("/chat/completions")
                    || uri.getPath().endsWith("/responses"));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
