package com.jinsang.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.util.LinkedMultiValueMap;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableWebSecurity
class SocialSecurity {
    @Bean
    SecurityFilterChain providerCallbacks(HttpSecurity http, SocialProviders providers, SocialFlow flow) throws Exception {
        // Enabling the client must not add a blanket default security chain to existing REST endpoints.
        http.securityMatcher(SocialFlow.AUTH_PATH + "/**", SocialFlow.CALLBACK_PATH + "/**")
                .authorizeHttpRequests(rules -> rules.anyRequest().permitAll())
                .securityContext(ctx -> ctx.securityContextRepository(new NullSecurityContextRepository()))
                .requestCache(cache -> cache.requestCache(new NullRequestCache()));
        if (providers.available()) {
            var oidc = new OidcUserService();
            oidc.setRetrieveUserInfo(request -> false);
            var naver = new DefaultOAuth2UserService();
            naver.setAttributesConverter(request -> SocialSecurity::naverIdentity);
            var exchange = new RestClientAuthorizationCodeTokenResponseClient();
            exchange.addParametersConverter(request -> {
                var parameters = new LinkedMultiValueMap<String, String>();
                if ("naver".equals(request.getClientRegistration().getRegistrationId())) {
                    parameters.add("state", request.getAuthorizationExchange().getAuthorizationRequest().getState());
                }
                return parameters;
            });
            http.oauth2Login(login -> login.clientRegistrationRepository(providers)
                    .authorizedClientRepository(discardTokens())
                    .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(resolver(providers, flow)))
                    .redirectionEndpoint(endpoint -> endpoint.baseUri(SocialFlow.CALLBACK_PATH + "/*"))
                    .tokenEndpoint(endpoint -> endpoint.accessTokenResponseClient(exchange))
                    .userInfoEndpoint(endpoint -> endpoint.oidcUserService(oidc).userService(request -> {
                        var user = naver.loadUser(request);
                        return new DefaultOAuth2User(java.util.List.of(new SimpleGrantedAuthority("ROLE_USER")),
                                Map.of("id", user.getName()), "id");
                    }))
                    .successHandler(flow::finish)
                    .failureHandler((request, response, exception) -> flow.redirect(request, response, "failed")));
        }
        return http.build();
    }

    static Map<String, Object> naverIdentity(Map<String, Object> attributes) {
        if ("00".equals(attributes.get("resultcode")) && attributes.get("response") instanceof Map<?, ?> data
                && data.get("id") instanceof String id && SocialAccounts.validIdentity("naver", id)) {
            return Map.of("id", id);
        }
        throw new OAuth2AuthenticationException(new OAuth2Error("invalid_userinfo"));
    }

    private OAuth2AuthorizationRequestResolver resolver(SocialProviders providers, SocialFlow flow) {
        var delegate = new DefaultOAuth2AuthorizationRequestResolver(providers, SocialFlow.AUTH_PATH);
        return new OAuth2AuthorizationRequestResolver() {
            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
                return bind(request, delegate.resolve(request));
            }
            @Override
            public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String provider) {
                return bind(request, delegate.resolve(request, provider));
            }
            private OAuth2AuthorizationRequest bind(HttpServletRequest request, OAuth2AuthorizationRequest authorization) {
                if (authorization == null) return null;
                String provider = authorization.getAttribute("registration_id");
                var intent = flow.startIntent(request, provider);
                if (intent == null) return null;
                flow.bind(request, intent, authorization.getState());
                return authorization;
            }
        };
    }

    private OAuth2AuthorizedClientRepository discardTokens() {
        return new OAuth2AuthorizedClientRepository() {
            @Override
            public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String id, Authentication principal,
                    HttpServletRequest request) { return null; }

            @Override
            public void saveAuthorizedClient(OAuth2AuthorizedClient client, Authentication principal,
                    HttpServletRequest request, HttpServletResponse response) {}

            @Override
            public void removeAuthorizedClient(String id, Authentication principal,
                    HttpServletRequest request, HttpServletResponse response) {}
        };
    }
}
