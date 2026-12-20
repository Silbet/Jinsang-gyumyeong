package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jinsang.testing.IsolatedTestDatabase;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.util.UriComponentsBuilder;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(SocialRedirectTest.FixtureConfiguration.class)
class SocialRedirectTest {
    private static final String ORIGIN = "http://127.0.0.1:15173";
    private static final String TEST_DB = "jdbc:h2:mem:jinsang_social_redirect_test";
    @Autowired MockMvc mvc;
    @Autowired DataSource dataSource;
    @Autowired SocialProviders providers;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        IsolatedTestDatabase.pin(registry, TEST_DB + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
                "sa", "", "public", "classpath:db/migration", "none");
    }

    @Test
    void usesOnlyDedicatedInMemoryDatabase() throws Exception {
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL().split(";", 2)[0]).isEqualTo(TEST_DB);
            assertThat(connection.getSchema()).isEqualTo("public");
        }
    }

    @Test
    void explicitStartUsesSpringAuthorizationCodeWithNonceAndGooglePkce() throws Exception {
        var started = mvc.perform(post(ORIGIN + "/api/v1/social/google/start")
                .header("X-Jinsang-Request", "1").header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"login\"}"))
                .andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) started.getRequest().getSession(false);
        assertThat(session).isNotNull();
        var page = mvc.perform(get(ORIGIN + "/api/oauth2/authorization/google").session(session))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        var location = URI.create(page.getRedirectedUrl());
        assertThat(location.getScheme()).isEqualTo("https");
        assertThat(location.getHost()).isEqualTo("accounts.google.com");
        var query = UriComponentsBuilder.fromUri(location).build().getQueryParams();
        assertThat(query.getFirst("scope")).isNotBlank();
        assertThat(URLDecoder.decode(query.getFirst("scope"), StandardCharsets.UTF_8).split(" +"))
                .containsExactlyInAnyOrder("openid", "email");
        assertThat(providers.findByRegistrationId("google").getProviderDetails().getUserInfoEndpoint().getUri())
                .isNullOrEmpty();
        assertThat(query.getFirst("response_type")).isEqualTo("code");
        assertThat(query.getFirst("state")).isNotBlank();
        assertThat(query.getFirst("nonce")).isNotBlank();
        assertThat(query.getFirst("code_challenge")).isNotBlank();
        assertThat(query.getFirst("code_challenge_method")).isEqualTo("S256");
    }

    @Test
    void createsKakaoOIDCRedirectWithoutContactingProvider() throws Exception {
        var query = redirectQuery("kakao", "kauth.kakao.com", "/oauth/authorize");
        assertThat(query.getFirst("scope")).isEqualTo("openid");
        assertThat(query.getFirst("nonce")).isNotBlank();
    }

    @Test
    void createsNaverAuthorizationRedirectWithoutContactingProvider() throws Exception {
        var query = redirectQuery("naver", "nid.naver.com", "/oauth2.0/authorize");
        assertThat(providers.findByRegistrationId("naver").getProviderDetails().getUserInfoEndpoint().getUri())
                .isEqualTo("https://openapi.naver.com/v1/nid/me");
        assertThat(query.getFirst("nonce")).isNull();
    }

    private org.springframework.util.MultiValueMap<String, String> redirectQuery(
            String provider, String host, String path) throws Exception {
        var started = mvc.perform(post(ORIGIN + "/api/v1/social/" + provider + "/start")
                .header("X-Jinsang-Request", "1").header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"login\"}"))
                .andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) started.getRequest().getSession(false);
        assertThat(session).isNotNull();
        var response = mvc.perform(get(ORIGIN + "/api/oauth2/authorization/" + provider).session(session))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        var location = URI.create(response.getRedirectedUrl());
        assertThat(location.getScheme()).isEqualTo("https");
        assertThat(location.getHost()).isEqualTo(host);
        assertThat(location.getPath()).isEqualTo(path);
        var query = UriComponentsBuilder.fromUri(location).build().getQueryParams();
        assertThat(query.getFirst("state")).isNotBlank();
        assertThat(query.getFirst("response_type")).isEqualTo("code");
        assertThat(query.getFirst("client_id")).isEqualTo("synthetic-" + provider + "-id");
        assertThat(URLDecoder.decode(query.getFirst("redirect_uri"), StandardCharsets.UTF_8))
                .isEqualTo(ORIGIN + "/api/login/oauth2/code/" + provider);
        return query;
    }

    @ParameterizedTest
    @ValueSource(strings = {"google", "kakao", "naver"})
    void cancellingOnProviderReturnsFailureOnceAndDoesNotLogIn(String provider) throws Exception {
        var started = mvc.perform(post(ORIGIN + "/api/v1/social/" + provider + "/start")
                .header("X-Jinsang-Request", "1").header("Origin", ORIGIN)
                .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"login\"}"))
                .andExpect(status().isOk()).andReturn();
        var session = (MockHttpSession) started.getRequest().getSession(false);
        assertThat(session).isNotNull();
        var response = mvc.perform(get(ORIGIN + "/api/oauth2/authorization/" + provider).session(session))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse();
        var location = URI.create(response.getRedirectedUrl());
        var query = UriComponentsBuilder.fromUri(location).build().getQueryParams();
        var state = URLDecoder.decode(query.getFirst("state"), StandardCharsets.UTF_8);
        mvc.perform(get(ORIGIN + "/api/login/oauth2/code/" + provider).session(session)
                .param("error", "access_denied").param("state", state))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/?social=return"));
        mvc.perform(get(ORIGIN + "/api/v1/social/result").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value("failed"));
        mvc.perform(get(ORIGIN + "/api/v1/social/result").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result").value(""));
        mvc.perform(get(ORIGIN + "/api/v1/sessions/current").session(session))
                .andExpect(status().isUnauthorized());
    }

    @TestConfiguration
    static class FixtureConfiguration {
        @Bean @Primary
        SocialProviders syntheticProviders() {
            var env = new MockEnvironment().withProperty("JG_OAUTH_ORIGIN", ORIGIN)
                    .withProperty("JG_OAUTH_GOOGLE_ENABLED", "true")
                    .withProperty("JG_OAUTH_GOOGLE_CLIENT_ID", "synthetic-google-id")
                    .withProperty("JG_OAUTH_GOOGLE_CLIENT_SECRET", "synthetic-google-secret")
                    .withProperty("JG_OAUTH_KAKAO_ENABLED", "true")
                    .withProperty("JG_OAUTH_KAKAO_CLIENT_ID", "synthetic-kakao-id")
                    .withProperty("JG_OAUTH_KAKAO_CLIENT_SECRET", "synthetic-kakao-secret")
                    .withProperty("JG_OAUTH_NAVER_ENABLED", "true")
                    .withProperty("JG_OAUTH_NAVER_CLIENT_ID", "synthetic-naver-id")
                    .withProperty("JG_OAUTH_NAVER_CLIENT_SECRET", "synthetic-naver-secret");
            env.setActiveProfiles("local");
            return new SocialProviders(env);
        }
    }
}
