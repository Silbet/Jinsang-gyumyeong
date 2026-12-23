package com.jinsang.auth;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.stereotype.Component;

@Component
class SocialProviders implements ClientRegistrationRepository {
    private final String origin;
    private final Map<String, ClientRegistration> enabled;

    SocialProviders(Environment environment) {
        this.origin = resolveOrigin(environment);
        Map<String, ClientRegistration> registrations = new LinkedHashMap<>();
        if (origin != null) {
            for (String provider : List.of("google", "kakao", "naver")) {
                String prefix = "JG_OAUTH_" + provider.toUpperCase(Locale.ROOT);
                if (!"true".equals(environment.getProperty(prefix + "_ENABLED"))) continue;
                String id = environment.getProperty(prefix + "_CLIENT_ID");
                String secret = environment.getProperty(prefix + "_CLIENT_SECRET");
                if (credential(id) && credential(secret)) {
                    registrations.put(provider, registration(provider, id, secret));
                }
            }
        }
        enabled = Map.copyOf(registrations);
    }

    String origin() { return origin; }

    boolean requestMatches(jakarta.servlet.http.HttpServletRequest request) {
        return origin != null && origin.equals(requestOrigin(request));
    }

    static String requestOrigin(jakarta.servlet.http.HttpServletRequest request) {
        String scheme = request.getScheme();
        int port = request.getServerPort();
        boolean defaultPort = ("https".equals(scheme) && port == 443) || ("http".equals(scheme) && port == 80);
        return defaultPort
                ? scheme + "://" + request.getServerName()
                : scheme + "://" + request.getServerName() + ":" + port;
    }

    boolean available() { return !enabled.isEmpty(); }

    @Override
    public ClientRegistration findByRegistrationId(String registrationId) { return enabled.get(registrationId); }

    private boolean credential(String value) {
        return value != null && value.matches("[A-Za-z0-9._~-]{8,256}");
    }

    private static String resolveOrigin(Environment environment) {
        String candidate = environment.getProperty("JG_OAUTH_ORIGIN");
        if (environment.matchesProfiles("local")) {
            return localOrigin(candidate);
        }
        if (environment.matchesProfiles("railway-demo")) {
            return railwayDemoOrigin(candidate, environment.getProperty("RAILWAY_PUBLIC_DOMAIN"));
        }
        return null;
    }

    static String localOrigin(String candidate) {
        if (candidate == null || !candidate.matches("http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}")) return null;
        URI value = URI.create(candidate);
        return value.getPort() <= 65535 ? candidate : null;
    }

    static String railwayDemoOrigin(String candidate, String publicDomain) {
        if (candidate == null || publicDomain == null
                || !publicDomain.matches("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+")) {
            return null;
        }
        String expected = "https://" + publicDomain;
        return expected.equals(candidate) ? expected : null;
    }

    private ClientRegistration registration(String provider, String id, String secret) {
        var builder = ClientRegistration.withRegistrationId(provider)
                .clientName(provider)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                .clientId(id).clientSecret(secret)
                .redirectUri(origin + "/api/login/oauth2/code/" + provider);
        return switch (provider) {
            case "google" -> builder.clientSettings(ClientRegistration.ClientSettings.builder().requireProofKey(true).build())
                    .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
                    .tokenUri("https://oauth2.googleapis.com/token").scope("openid")
                    .issuerUri("https://accounts.google.com").jwkSetUri("https://www.googleapis.com/oauth2/v3/certs")
                    .userNameAttributeName("sub").build();
            case "kakao" -> builder.authorizationUri("https://kauth.kakao.com/oauth/authorize")
                    .tokenUri("https://kauth.kakao.com/oauth/token").scope("openid")
                    .issuerUri("https://kauth.kakao.com").jwkSetUri("https://kauth.kakao.com/.well-known/jwks.json")
                    .userNameAttributeName("sub").build();
            case "naver" -> builder.authorizationUri("https://nid.naver.com/oauth2.0/authorize")
                    .tokenUri("https://nid.naver.com/oauth2.0/token")
                    .userInfoUri("https://openapi.naver.com/v1/nid/me").userNameAttributeName("id").build();
            default -> throw new IllegalArgumentException("Unsupported provider");
        };
    }
}
