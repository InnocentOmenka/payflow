package com.innocodes.payflow.traffic;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
public class TrafficConfiguration {
  @Bean
  FilterRegistrationBean<OncePerRequestFilter> correlation() {
    var filter =
        new OncePerRequestFilter() {
          protected void doFilterInternal(
              HttpServletRequest r, HttpServletResponse s, FilterChain chain)
              throws ServletException, IOException {
            String id = r.getHeader("X-Correlation-ID");
            if (id == null || !id.matches("[A-Za-z0-9_-]{8,64}")) id = UUID.randomUUID().toString();
            s.setHeader("X-Correlation-ID", id);
            MDC.put("correlationId", id);
            final String correlation = id;
            var request =
                new HttpServletRequestWrapper(r) {
                  @Override
                  public String getHeader(String name) {
                    return "X-Correlation-ID".equalsIgnoreCase(name)
                        ? correlation
                        : super.getHeader(name);
                  }

                  @Override
                  public Enumeration<String> getHeaders(String name) {
                    return "X-Correlation-ID".equalsIgnoreCase(name)
                        ? Collections.enumeration(List.of(correlation))
                        : super.getHeaders(name);
                  }

                  @Override
                  public Enumeration<String> getHeaderNames() {
                    var names = new ArrayList<>(Collections.list(super.getHeaderNames()));
                    names.removeIf("X-Correlation-ID"::equalsIgnoreCase);
                    names.add("X-Correlation-ID");
                    return Collections.enumeration(names);
                  }
                };
            try {
              chain.doFilter(request, s);
            } finally {
              MDC.remove("correlationId");
            }
          }
        };
    var bean = new FilterRegistrationBean<OncePerRequestFilter>(filter);
    bean.setOrder(-120);
    bean.setName("payflow-correlation");
    return bean;
  }

  @Bean
  @ConditionalOnProperty(name = "payflow.rate-limit.enabled", havingValue = "true")
  FilterRegistrationBean<OncePerRequestFilter> clientRate(
      StringRedisTemplate redis,
      io.micrometer.core.instrument.MeterRegistry metrics,
      @org.springframework.beans.factory.annotation.Value("${spring.application.name}")
          String service,
      @org.springframework.beans.factory.annotation.Value("${payflow.rate-limit.read-capacity:100}")
          int reads,
      @org.springframework.beans.factory.annotation.Value(
              "${payflow.rate-limit.mutation-capacity:10}")
          int mutations,
      @org.springframework.beans.factory.annotation.Value("${payflow.rate-limit.window-seconds:60}")
          int window,
      @org.springframework.beans.factory.annotation.Value("${payflow.redis.recovery-required:false}") boolean recovery,
      @org.springframework.beans.factory.annotation.Value("${payflow.redis.recovery-seconds:3600}") int recoverySeconds) {
    return limiter(redis, metrics, service, false, -110, reads, mutations, window, recovery, recoverySeconds);
  }

  @Bean
  @ConditionalOnProperty(name = "payflow.rate-limit.enabled", havingValue = "true")
  FilterRegistrationBean<OncePerRequestFilter> userRate(
      StringRedisTemplate redis,
      io.micrometer.core.instrument.MeterRegistry metrics,
      @org.springframework.beans.factory.annotation.Value("${spring.application.name}")
          String service,
      @org.springframework.beans.factory.annotation.Value("${payflow.rate-limit.read-capacity:100}")
          int reads,
      @org.springframework.beans.factory.annotation.Value(
              "${payflow.rate-limit.mutation-capacity:10}")
          int mutations,
      @org.springframework.beans.factory.annotation.Value("${payflow.rate-limit.window-seconds:60}")
          int window,
      @org.springframework.beans.factory.annotation.Value("${payflow.redis.recovery-required:false}") boolean recovery,
      @org.springframework.beans.factory.annotation.Value("${payflow.redis.recovery-seconds:3600}") int recoverySeconds) {
    return limiter(redis, metrics, service, true, -90, reads, mutations, window, recovery, recoverySeconds);
  }

  static FilterRegistrationBean<OncePerRequestFilter> limiter(
      StringRedisTemplate redis,
      io.micrometer.core.instrument.MeterRegistry metrics,
      String service,
      boolean user,
      int order,
      int reads,
      int mutations,
      int window) {
    return limiter(redis, metrics, service, user, order, reads, mutations, window, false, 3600);
  }

  static FilterRegistrationBean<OncePerRequestFilter> limiter(
      StringRedisTemplate redis, io.micrometer.core.instrument.MeterRegistry metrics,
      String service, boolean user, int order, int reads, int mutations, int window,
      boolean recovery, int recoverySeconds) {
    if (recoverySeconds < 3600 && recovery) throw new IllegalArgumentException("Recovery window must cover Guardian velocity windows");
    if (reads < 1 || mutations < 1 || window < 1)
      throw new IllegalArgumentException("Rate limits must be positive");
    var filter =
        new OncePerRequestFilter() {
          protected void doFilterInternal(
              HttpServletRequest r, HttpServletResponse s, FilterChain chain)
              throws ServletException, IOException {
            if (r.getRequestURI().startsWith("/actuator/health")) {
              chain.doFilter(r, s);
              return;
            }
            String principal =
                r.getRemoteAddr(); // Never trust a caller-controlled forwarding header.
            if (user) {
              var authentication = SecurityContextHolder.getContext().getAuthentication();
              if (!(authentication instanceof JwtAuthenticationToken jwt)) {
                chain.doFilter(r, s);
                return;
              }
              principal = jwt.getToken().getIssuer() + ":" + jwt.getToken().getSubject();
            }
            boolean mutation = !Set.of("GET", "HEAD", "OPTIONS").contains(r.getMethod());
            int capacity = mutation ? mutations : reads;
            String key =
                "payflow:v1:rate:"
                    + service
                    + ":"
                    + (user ? "user:" : "ip:")
                    + digest(principal)
                    + ":"
                    + (mutation ? "mutation" : "read");
            try {
              List<?> result =
                  redis.execute(
                      BUCKET, List.of(key), String.valueOf(capacity), String.valueOf(window),
                      String.valueOf(recovery), String.valueOf(recoverySeconds));
              if (result == null) throw new IllegalStateException();
              if (((Number) result.getFirst()).longValue() < 0) throw new IllegalStateException("Redis recovery quarantine");
              if (((Number) result.getFirst()).longValue() == 0) {
                metrics
                    .counter("payflow.rate.rejections", "boundary", user ? "user" : "client")
                    .increment();
                s.setStatus(429);
                s.setHeader("Retry-After", String.valueOf(result.get(1)));
                s.setContentType("application/json");
                s.getWriter().write("{\"code\":\"RATE_LIMITED\"}");
                return;
              }
            } catch (RuntimeException outage) {
              metrics.counter("payflow.rate.unavailable").increment();
              s.setStatus(503);
              s.setHeader("Retry-After", "1");
              s.setContentType("application/json");
              s.getWriter().write("{\"code\":\"RATE_LIMIT_UNAVAILABLE\"}");
              return;
            }
            chain.doFilter(r, s);
          }
        };
    var bean = new FilterRegistrationBean<OncePerRequestFilter>(filter);
    bean.setName(user ? "payflow-user-rate" : "payflow-client-rate");
    bean.setOrder(order);
    return bean;
  }

  public static final DefaultRedisScript<List> BUCKET =
      new DefaultRedisScript<>(
          RedisRecovery.lua(3, 4, "{-1,1}") + "local t=redis.call('TIME');local now=t[1]*1000+math.floor(t[2]/1000);local"
              + " cap=tonumber(ARGV[1]);local window=tonumber(ARGV[2])*1000;local"
              + " v=redis.call('HMGET',KEYS[1],'tokens','time');local tokens=tonumber(v[1]) or"
              + " cap;local last=tonumber(v[2]) or"
              + " now;tokens=math.min(cap,tokens+math.max(0,now-last)*cap/window);local"
              + " allowed=0;if tokens>=1 then tokens=tokens-1;allowed=1"
              + " end;redis.call('HSET',KEYS[1],'tokens',tokens,'time',now);redis.call('PEXPIRE',KEYS[1],window*2);return"
              + " {allowed,math.max(1,math.ceil((1-tokens)*window/cap/1000))}",
          List.class);

  static String digest(String v) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
