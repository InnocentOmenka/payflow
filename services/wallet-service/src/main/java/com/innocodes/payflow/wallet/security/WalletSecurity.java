package com.innocodes.payflow.wallet.security;

import com.innocodes.payflow.security.PlatformHttpSecurity;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@Import({PlatformHttpSecurity.class, com.innocodes.payflow.traffic.TrafficConfiguration.class})
public class WalletSecurity {
  @Bean
  @Order(99)
  SecurityFilterChain fallback(HttpSecurity http) throws Exception {
    return http.authorizeHttpRequests(
            a ->
                a.requestMatchers(
                        "/actuator/health",
                        "/actuator/health/liveness",
                        "/actuator/health/readiness")
                    .permitAll()
                    .anyRequest()
                    .denyAll())
        .build();
  }
}
