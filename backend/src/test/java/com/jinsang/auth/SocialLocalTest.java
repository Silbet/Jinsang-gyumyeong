package com.jinsang.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SocialLocalTest {
    private MockEnvironment configuration() {
        var env = new MockEnvironment().withProperty("JG_OAUTH_ORIGIN", "http://127.0.0.1:15173")
                .withProperty("JG_OAUTH_NAVER_ENABLED", "true")
                .withProperty("JG_OAUTH_NAVER_CLIENT_ID", "synthetic-client-id")
                .withProperty("JG_OAUTH_NAVER_CLIENT_SECRET", "synthetic-client-secret");
        env.setActiveProfiles("local");
        return env;
    }

    @Test
    void providersAreOffWithoutSettingsOrOutsideLocalProfile() {
        assertThat(new SocialProviders(new MockEnvironment()).available()).isFalse();
        assertThat(SocialProviders.localOrigin("http://127.0.0.1:15173")).isEqualTo("http://127.0.0.1:15173");
        assertThat(SocialProviders.localOrigin("https://example.invalid")).isNull();
        var props = configuration();
        props.setActiveProfiles("test");
        assertThat(new SocialProviders(props).available()).isFalse();
        props.setActiveProfiles("prod");
        assertThat(new SocialProviders(props).available()).isFalse();
    }

    @Test
    void railwayDemoProfileAllowsOnlyMatchingPublicHttpsDomain() throws Exception {
        var env = new MockEnvironment()
                .withProperty("RAILWAY_PUBLIC_DOMAIN", "demo.up.railway.app")
                .withProperty("JG_OAUTH_ORIGIN", "https://demo.up.railway.app")
                .withProperty("JG_OAUTH_GOOGLE_ENABLED", "true")
                .withProperty("JG_OAUTH_GOOGLE_CLIENT_ID", "synthetic-google-id")
                .withProperty("JG_OAUTH_GOOGLE_CLIENT_SECRET", "synthetic-google-secret");
        env.setActiveProfiles("railway-demo");

        var providers = new SocialProviders(env);
        assertThat(providers.available()).isTrue();
        assertThat(providers.findByRegistrationId("google").getRedirectUri())
                .isEqualTo("https://demo.up.railway.app/api/login/oauth2/code/google");

        var matchingRequest = new MockHttpServletRequest();
        matchingRequest.setScheme("https");
        matchingRequest.setServerName("demo.up.railway.app");
        matchingRequest.setServerPort(443);
        assertThat(providers.requestMatches(matchingRequest)).isTrue();

        var wrongHostRequest = new MockHttpServletRequest();
        wrongHostRequest.setScheme("https");
        wrongHostRequest.setServerName("other.up.railway.app");
        wrongHostRequest.setServerPort(443);
        assertThat(providers.requestMatches(wrongHostRequest)).isFalse();

        var mvc = MockMvcBuilders.standaloneSetup(new SocialFlow(providers, mock(SocialAccounts.class))).build();
        mvc.perform(get("https://demo.up.railway.app:443/api/v1/social/providers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.google").value(true))
                .andExpect(jsonPath("$.kakao").value(false));

        var mismatchedOrigin = new MockEnvironment()
                .withProperty("RAILWAY_PUBLIC_DOMAIN", "demo.up.railway.app")
                .withProperty("JG_OAUTH_ORIGIN", "https://evil.example.invalid")
                .withProperty("JG_OAUTH_GOOGLE_ENABLED", "true")
                .withProperty("JG_OAUTH_GOOGLE_CLIENT_ID", "synthetic-google-id")
                .withProperty("JG_OAUTH_GOOGLE_CLIENT_SECRET", "synthetic-google-secret");
        mismatchedOrigin.setActiveProfiles("railway-demo");
        assertThat(new SocialProviders(mismatchedOrigin).available()).isFalse();

        var httpOrigin = new MockEnvironment()
                .withProperty("RAILWAY_PUBLIC_DOMAIN", "demo.up.railway.app")
                .withProperty("JG_OAUTH_ORIGIN", "http://demo.up.railway.app")
                .withProperty("JG_OAUTH_GOOGLE_ENABLED", "true")
                .withProperty("JG_OAUTH_GOOGLE_CLIENT_ID", "synthetic-google-id")
                .withProperty("JG_OAUTH_GOOGLE_CLIENT_SECRET", "synthetic-google-secret");
        httpOrigin.setActiveProfiles("railway-demo");
        assertThat(new SocialProviders(httpOrigin).available()).isFalse();
    }

    @Test
    void sameOriginStartRequiresFreshPasswordForLinkButNotSignIn() throws Exception {
        var providers = new SocialProviders(configuration());
        var accounts = mock(SocialAccounts.class);
        var mvc = MockMvcBuilders.standaloneSetup(new SocialFlow(providers, accounts)).build();
        mvc.perform(get("http://127.0.0.1:15173/api/v1/social/providers"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.naver").value(true))
                .andExpect(jsonPath("$.kakao").value(false));
        mvc.perform(post("http://127.0.0.1:15173/api/v1/social/naver/start")
                .header("X-Jinsang-Request", "1").header("Origin", "http://127.0.0.1:15173")
                .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"link\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("http://127.0.0.1:15173/api/v1/social/naver/start")
                .header("X-Jinsang-Request", "1").header("Origin", "http://127.0.0.1:15173")
                .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"login\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.next").value("/api/oauth2/authorization/naver"));
        verify(accounts, never()).link(anyString(), anyString(), any());
    }

    @Test
    void unavailableIdentityNeverStartsALocalSession() throws Exception {
        var accounts = mock(SocialAccounts.class);
        when(accounts.signInOrCreate("naver", "snapshot01")).thenReturn(Optional.empty());
        var flow = new SocialFlow(new SocialProviders(configuration()), accounts);
        var request = new MockHttpServletRequest();
        request.setServerName("127.0.0.1");
        request.setServerPort(15173);
        request.addParameter("state", "fixture-state");
        request.getSession();
        flow.bind(request, new SocialFlow.Intent("naver", null, Instant.now().plusSeconds(60)), "fixture-state");
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        var validated = new OAuth2AuthenticationToken(
                new DefaultOAuth2User(authorities, Map.of("id", "snapshot01"), "id"), authorities, "naver");
        var response = new MockHttpServletResponse();
        flow.finish(request, response, validated);
        assertThat(response.getRedirectedUrl()).isEqualTo("/?social=return");
        assertThat(flow.result(request).getBody()).containsEntry("result", "failed");
        assertThat(flow.result(request).getBody()).containsEntry("result", "");
        assertThat(AuthController.currentLogin(request)).isNull();
    }

    @Test
    void linkedFixtureUsesOnlyExistingLocalSessionIdentity() throws Exception {
        var accounts = mock(SocialAccounts.class);
        var fixture = mock(AppUser.class);
        when(fixture.id()).thenReturn(12L);
        when(fixture.passwordHash()).thenReturn("synthetic-credential-hash");
        when(accounts.signInOrCreate("naver", "snapshot01")).thenReturn(Optional.of(fixture));
        var flow = new SocialFlow(new SocialProviders(configuration()), accounts);
        var request = new MockHttpServletRequest();
        request.setServerName("127.0.0.1");
        request.setServerPort(15173);
        request.addParameter("state", "fixture-state");
        request.getSession();
        flow.bind(request, new SocialFlow.Intent("naver", null, Instant.now().plusSeconds(60)), "fixture-state");
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        var validated = new OAuth2AuthenticationToken(
                new DefaultOAuth2User(authorities, Map.of("id", "snapshot01"), "id"), authorities, "naver");
        flow.finish(request, new MockHttpServletResponse(), validated);
        assertThat(AuthController.currentLogin(request)).isEqualTo(
                new AuthController.LoginSession(12, PasswordHasher.version("synthetic-credential-hash")));
        assertThat(flow.result(request).getBody()).containsEntry("result", "signed-in");
    }

    @Test
    void linkedIdentityLookupDoesNotSubstituteEmailForSubject() {
        var users = mock(AppUserRepository.class);
        var identities = mock(SocialIdentityRepository.class);
        var account = new SocialAccounts(users, identities, mock(PasswordHasher.class));
        when(identities.findByProviderAndSubject("google", "provider-subject-1"))
                .thenReturn(Optional.of(new SocialIdentity("google", "provider-subject-1", 12)));
        var user = new AppUser("fixture@example.invalid", "unused");
        when(users.findById(12L)).thenReturn(Optional.of(user));
        assertThat(account.findLinked("google", "provider-subject-1")).contains(user);
        assertThat(account.findLinked("kakao", "provider-subject-1")).isEmpty();
        assertThat(account.findLinked("google", "fixture@example.invalid")).isEmpty();
        verify(users, never()).findByEmail(anyString());
    }

    @Test
    void existingIdentityCannotBeReassignedToAnotherMember() {
        var users = mock(AppUserRepository.class);
        var identities = mock(SocialIdentityRepository.class);
        var account = new SocialAccounts(users, identities, mock(PasswordHasher.class));
        var member = new AppUser("fixture@example.invalid", "test-hash");
        when(users.lockById(12L)).thenReturn(Optional.of(member));
        when(identities.findByProviderAndSubject("naver", "provider-subject-1"))
                .thenReturn(Optional.of(new SocialIdentity("naver", "provider-subject-1", 99)));
        assertThat(account.link("naver", "provider-subject-1",
                new AuthController.LoginSession(12, PasswordHasher.version("test-hash")))).isFalse();
        verify(identities, never()).saveAndFlush(any());
    }

    @Test
    void naverResponseRetainsOnlyNestedProviderIdentifier() {
        assertThat(SocialSecurity.naverIdentity(Map.of("resultcode", "00",
                "response", Map.of("id", "fixture1", "email", "ignored@example.invalid"))))
                .isEqualTo(Map.of("id", "fixture1"));
        assertThatThrownBy(() -> SocialSecurity.naverIdentity(Map.of("resultcode", "00",
                "response", Map.of("email", "ignored@example.invalid"))))
                .isInstanceOf(OAuth2AuthenticationException.class);
    }
}
