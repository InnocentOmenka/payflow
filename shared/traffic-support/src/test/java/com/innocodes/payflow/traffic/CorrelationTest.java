package com.innocodes.payflow.traffic;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.*;

class CorrelationTest {
  @Test
  void generatedAndNormalizedIdentityIsForwardedAndMdcIsAlwaysCleared() throws Exception {
    for (String header : new String[] {"valid-correlation-001", "bad untrusted header", ""}) {
      var request = new MockHttpServletRequest("GET", "/api/v1/platform/wallets");
      if (!header.isEmpty()) request.addHeader("X-Correlation-ID", header);
      var response = new MockHttpServletResponse();
      var filter = new TrafficConfiguration().correlation().getFilter();
      assertThrows(
          IllegalStateException.class,
          () ->
              filter.doFilter(
                  request,
                  response,
                  (r, s) -> {
                    String actual = ((HttpServletRequest) r).getHeader("x-correlation-id");
                    assertEquals(response.getHeader("X-Correlation-ID"), actual);
                    assertEquals(actual, MDC.get("correlationId"));
                    assertTrue(actual.matches("[A-Za-z0-9_-]{8,64}"));
                    if (header.startsWith("valid")) assertEquals(header, actual);
                    throw new IllegalStateException("fixture failure");
                  }));
      assertNull(MDC.get("correlationId"));
    }
  }
}
