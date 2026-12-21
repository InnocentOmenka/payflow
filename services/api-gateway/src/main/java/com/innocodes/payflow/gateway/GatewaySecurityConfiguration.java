package com.innocodes.payflow.gateway;

import com.innocodes.payflow.security.KeycloakAccessTokens;
import com.innocodes.payflow.security.PlatformHttpSecurity;
import com.innocodes.payflow.security.SecurityErrors;
import com.innocodes.payflow.traffic.TrafficConfiguration;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.server.mvc.filter.HttpHeadersFilter.RequestHttpHeadersFilter;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Wallet routes are secured by {@link PlatformHttpSecurity}. Everything else falls through to this
 * chain: anonymous health probes are allowed, and every other path is denied (401 without a valid
 * token, 403 with one).
 */
@Configuration(proxyBeanMethods = false)
@Import({PlatformHttpSecurity.class, TrafficConfiguration.class})
public class GatewaySecurityConfiguration {
    @Bean
    @Order(1)
    SecurityFilterChain denyEverythingElse(HttpSecurity http,
            @Value("${payflow.platform.issuer}") String issuer,
            @Value("${payflow.platform.jwks}") String jwks,
            @Value("${payflow.audience:payflow-wallet-api}") String audience) throws Exception {
        var decoder = KeycloakAccessTokens.decoder(issuer, jwks, audience);
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness").permitAll()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors.authenticationEntryPoint(SecurityErrors.unauthorized())
                        .accessDeniedHandler(SecurityErrors.forbidden()))
                .oauth2ResourceServer(resource -> resource.jwt(jwt -> jwt.decoder(decoder))
                        .authenticationEntryPoint(SecurityErrors.unauthorized())
                        .accessDeniedHandler(SecurityErrors.forbidden()))
                .build();
    }

    /** Callers cannot impersonate anyone by sending identity headers; only the bearer token counts. */
    @Bean
    RequestHttpHeadersFilter removeUntrustedIdentityHeaders() {
        return (headers, request) -> {
            var forwarded = new HttpHeaders();
            forwarded.putAll(headers);
            forwarded.headerNames().stream().filter(this::identityHeader).toList().forEach(forwarded::remove);
            return forwarded; // Authorization, Idempotency-Key and content headers remain unchanged.
        };
    }

    private boolean identityHeader(String header) {
        String name = header.toLowerCase(Locale.ROOT);
        return name.startsWith("x-user-") || name.startsWith("x-merchant-") || name.startsWith("x-principal-")
                || name.startsWith("x-authenticated-")
                || Set.of("x-user", "x-merchant", "x-principal", "x-role", "x-roles", "x-subject", "x-issuer").contains(name);
    }
}
