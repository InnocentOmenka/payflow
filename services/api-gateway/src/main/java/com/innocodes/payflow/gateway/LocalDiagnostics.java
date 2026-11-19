package com.innocodes.payflow.gateway;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;

/** Explicit local-only opt-in; not enabled by default or by an incoming request header. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "payflow.diagnostics.enabled", havingValue = "true")
public class LocalDiagnostics {
  @Bean
  FilterRegistrationBean<Filter> instanceHeader(@Value("${HOSTNAME:local}") String instance) {
    Filter filter =
        new Filter() {
          public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
              throws IOException, ServletException {
            ((HttpServletResponse) response).setHeader("X-PayFlow-Instance", instance);
            chain.doFilter(request, response);
          }
        };
    var registration = new FilterRegistrationBean<>(filter);
    registration.setOrder(-125);
    return registration;
  }
}
