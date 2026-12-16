package org.campusos.identity;

import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.client.web.*;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.web.util.UriComponentsBuilder;

@Configuration
class LoginSecurity {
    @Bean
    ClientRegistrationRepository clients(@Value("${campusos.origin}") String origin,
            @Value("${campusos.issuer}") String issuer, @Value("${campusos.oidc.internal}") String internal,
            @Value("${campusos.oidc.secret}") String secret) {
        var client = ClientRegistration.withRegistrationId("keycloak")
                .clientId("campusos-web").clientSecret(secret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(origin + "/api/login/callback/keycloak")
                .scope("openid", "profile")
                .issuerUri(issuer)
                .authorizationUri(issuer + "/protocol/openid-connect/auth")
                .tokenUri(internal + "/protocol/openid-connect/token")
                .jwkSetUri(internal + "/protocol/openid-connect/certs")
                .clientName("CampusOS").build();
        return new InMemoryClientRegistrationRepository(client);
    }

    @Bean
    SecurityFilterChain applicationSecurity(HttpSecurity http, ClientRegistrationRepository clients,
            @Value("${campusos.origin}") String origin, @Value("${campusos.issuer}") String issuer) {
        var resolver = new DefaultOAuth2AuthorizationRequestResolver(clients, "/api/login/start");
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        var providerLogout = UriComponentsBuilder.fromUriString(issuer + "/protocol/openid-connect/logout")
                .queryParam("client_id", "campusos-web")
                .queryParam("post_logout_redirect_uri", origin + "/").build().encode().toUriString();
        http.authorizeHttpRequests(auth -> auth
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers("/api/v1/environment", "/v3/api-docs/**", "/swagger-ui/**",
                        "/swagger-ui.html", "/api/login/start/**", "/api/login/callback/**").permitAll()
                .requestMatchers("/api/v1/me", "/api/v1/me/active-institution", "/api/v1/workspace", "/api/v1/csrf").authenticated()
                .anyRequest().denyAll())
            .requestCache(cache -> cache.disable())
            .exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .sessionManagement(sessions -> sessions.sessionFixation(fixation -> fixation.newSession()))
            .oauth2Login(login -> login
                .authorizedClientRepository(new HttpSessionOAuth2AuthorizedClientRepository())
                .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(resolver))
                .redirectionEndpoint(endpoint -> endpoint.baseUri("/api/login/callback/*"))
                .defaultSuccessUrl(origin + "/", true)
                .failureUrl(origin + "/?login=failed"))
            .logout(logout -> logout.logoutUrl("/api/logout")
                .logoutSuccessHandler((request, response, authentication) -> {
                    response.addHeader("Set-Cookie", ResponseCookie.from("CAMPUSOS_SESSION", "")
                            .path("/api").secure(true).httpOnly(true).sameSite("Lax").maxAge(0).build().toString());
                    response.sendRedirect(providerLogout);
                }));
        return http.build();
    }
}
