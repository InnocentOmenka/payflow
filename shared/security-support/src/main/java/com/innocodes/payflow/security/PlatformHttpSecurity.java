package com.innocodes.payflow.security;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.*;

/** Explicitly imported by Gateway/wallet only. Legacy merchant routes retain their own policy. */
@Configuration(proxyBeanMethods = false)
public class PlatformHttpSecurity {
  @Bean
  @Order(0)
  SecurityFilterChain platformSecurity(
      HttpSecurity http,
      @Value("${payflow.platform.issuer:${spring.security.oauth2.resourceserver.jwt.issuer-uri}}")
          String issuer,
      @Value("${payflow.platform.jwks:${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}}")
          String jwks,
      @Value("${payflow.audience:payflow-wallet-api}") String audience,
      @Value("${payflow.cors-origins:http://localhost:5173}") String origins)
      throws Exception {
    var cors = new CorsConfiguration();
    cors.setAllowedOrigins(Arrays.asList(origins.split(",")));
    cors.setAllowedMethods(List.of("GET", "POST", "PUT", "OPTIONS"));
    cors.setAllowedHeaders(
        List.of("Authorization", "Content-Type", "Idempotency-Key", "X-Correlation-ID"));
    cors.setExposedHeaders(List.of("X-Correlation-ID", "Retry-After"));
    cors.setAllowCredentials(false);
    var source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", cors);
    var decoder = KeycloakAccessTokens.decoder(issuer, jwks, audience);
    http.securityMatcher(
            "/api/v1/platform/**", "/actuator/prometheus",
            "/api/v1/customers", "/api/v1/customers/**",
            "/api/v1/wallets", "/api/v1/wallets/**",
            "/api/v1/transactions", "/api/v1/transactions/**",
            "/api/v1/transfers", "/api/v1/transfers/**",
            "/api/v1/merchant-payments", "/api/v1/merchant-payments/**",
            "/api/v1/fundings", "/api/v1/fundings/**",
            "/api/v1/withdrawals", "/api/v1/withdrawals/**",
            "/api/v1/withdrawal-recipients", "/api/v1/withdrawal-recipients/**",
            "/api/v1/notifications", "/api/v1/notifications/**")
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(c -> c.disable())
        .requestCache(c -> c.disable())
        .formLogin(c -> c.disable())
        .httpBasic(c -> c.disable())
        .cors(c -> c.configurationSource(source))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers("/api/v1/platform/provider/webhook")
                    .permitAll()
                    .requestMatchers("/api/v1/platform/metrics", "/actuator/prometheus")
                    .hasRole("METRICS")
                    .requestMatchers("/api/v1/platform/support/**")
                    .hasAnyRole("SUPPORT", "ADMIN")
                    .requestMatchers("/api/v1/platform/admin/**")
                    .hasRole("ADMIN")
                    .requestMatchers("/api/v1/platform/merchant/**")
                    .hasAnyRole("MERCHANT", "ADMIN")
                    .requestMatchers(HttpMethod.GET, "/api/v1/platform/**")
                    .hasAnyRole("CUSTOMER", "MERCHANT", "ADMIN")
                    .anyRequest()
                    .hasAnyRole("CUSTOMER", "MERCHANT", "ADMIN"))
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(SecurityErrors.unauthorized())
                    .accessDeniedHandler(SecurityErrors.forbidden()))
        .oauth2ResourceServer(
            o ->
                o.jwt(
                        j ->
                            j.decoder(decoder)
                                .jwtAuthenticationConverter(
                                    jwt -> {
                                      var authorities = new ArrayList<SimpleGrantedAuthority>();
                                      if ("payflow-observability"
                                          .equals(jwt.getClaimAsString("azp"))) {
                                        String scope = jwt.getClaimAsString("scope");
                                        if (scope != null
                                            && Arrays.asList(scope.split(" "))
                                                .contains("metrics.read"))
                                          authorities.add(
                                              new SimpleGrantedAuthority("ROLE_METRICS"));
                                      }
                                      if (!"payflow-wallet-portal"
                                          .equals(jwt.getClaimAsString("azp")))
                                        return new JwtAuthenticationToken(jwt, authorities);
                                      Map<String, Object> realm = jwt.getClaim("realm_access");
                                      if (realm != null
                                          && realm.get("roles") instanceof Collection<?> roles)
                                        for (Object role : roles)
                                          if (Set.of("CUSTOMER", "MERCHANT", "ADMIN", "SUPPORT")
                                              .contains(role))
                                            authorities.add(
                                                new SimpleGrantedAuthority("ROLE_" + role));
                                      return new JwtAuthenticationToken(jwt, authorities);
                                    }))
                    .authenticationEntryPoint(SecurityErrors.unauthorized())
                    .accessDeniedHandler(SecurityErrors.forbidden()));
    return http.build();
  }
}
