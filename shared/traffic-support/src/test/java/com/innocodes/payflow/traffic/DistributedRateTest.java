package com.innocodes.payflow.traffic;

import static org.junit.jupiter.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.*;

@Testcontainers
class DistributedRateTest {
  @Container
  static GenericContainer<?> redis =
      new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

  LettuceConnectionFactory connection() {
    var f = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
    f.afterPropertiesSet();
    f.start();
    return f;
  }

  @Test
  void twoGatewayInstancesShareCapacityAndIgnoreForgedProxyHeaders() throws Exception {
    var f1 = connection();
    var f2 = connection();
    try {
      var registry = new SimpleMeterRegistry();
      var one = new StringRedisTemplate(f1);
      var two = new StringRedisTemplate(f2);
      OncePerRequestFilter a =
          TrafficConfiguration.limiter(one, registry, "gateway", false, -110, 5, 2, 60).getFilter();
      OncePerRequestFilter b =
          TrafficConfiguration.limiter(two, registry, "gateway", false, -110, 5, 2, 60).getFilter();
      for (int i = 0; i < 6; i++) {
        var r = new MockHttpServletRequest("GET", "/api/v1/platform/wallets");
        r.setRemoteAddr("192.0.2.1");
        r.addHeader("X-Forwarded-For", "198.51.100." + i);
        var s = new MockHttpServletResponse();
        (i % 2 == 0 ? a : b).doFilter(r, s, new MockFilterChain());
        assertEquals(i < 5 ? 200 : 429, s.getStatus());
        if (i == 5) assertNotNull(s.getHeader("Retry-After"));
      }
      var keys = one.keys("payflow:v1:rate:gateway:*");
      assertEquals(1, keys.size());
      assertTrue(one.getExpire(keys.iterator().next()) <= 120);
      assertEquals(1, registry.counter("payflow.rate.rejections", "boundary", "client").count());
    } finally {
      f1.destroy();
      f2.destroy();
    }
  }

  @Test
  void redisOutageReturns503InsteadOfBypassingLimit() throws Exception {
    var f = new LettuceConnectionFactory("127.0.0.1", 1);
    f.afterPropertiesSet();
    f.start();
    try {
      var filter =
          TrafficConfiguration.limiter(
                  new StringRedisTemplate(f),
                  new SimpleMeterRegistry(),
                  "gateway",
                  false,
                  -110,
                  5,
                  2,
                  60)
              .getFilter();
      var s = new MockHttpServletResponse();
      filter.doFilter(
          new MockHttpServletRequest("POST", "/api/v1/payments"), s, new MockFilterChain());
      assertEquals(503, s.getStatus());
      assertEquals("1", s.getHeader("Retry-After"));
    } finally {
      f.destroy();
    }
  }
  @Test
  void redisStateLossQuarantinesTrafficUntilVelocityWindowHasElapsed() throws Exception {
    var f = connection();
    try {
      var redis = new StringRedisTemplate(f);
      redis.delete(java.util.List.of("payflow:v1:critical:ready", "payflow:v1:critical:since"));
      var filter = TrafficConfiguration.limiter(redis, new SimpleMeterRegistry(), "recovery-test",
          false, -110, 5, 2, 60, true, 3600).getFilter();
      var first = new MockHttpServletResponse();
      filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/platform/wallets"), first, new MockFilterChain());
      assertEquals(503, first.getStatus());
      redis.opsForValue().set("payflow:v1:critical:since", String.valueOf(java.time.Instant.now().getEpochSecond() - 3601));
      var recovered = new MockHttpServletResponse();
      filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/platform/wallets"), recovered, new MockFilterChain());
      assertEquals(200, recovered.getStatus());
      assertEquals("v1", redis.opsForValue().get("payflow:v1:critical:ready"));
      redis.delete("payflow:v1:critical:ready");
      var restarted = new MockHttpServletResponse();
      filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/platform/wallets"), restarted, new MockFilterChain());
      assertEquals(503, restarted.getStatus());
    } finally { f.destroy(); }
  }

}
