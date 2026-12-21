package com.innocodes.payflow.wallet.paystack.infrastructure;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.shared.domain.Money;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ProviderSecurityTest {
  final Instant now = Instant.parse("2026-11-19T10:00:00Z");
  final String signing = "whsec_fixture_not_a_real_secret";

  @Test
  void modernSignatureAcceptsOnlyExactRawBodyAndFreshTimestamp() {
    var verifier = new WebhookVerifier(signing, "", false, "paystack-test", Clock.fixed(now, ZoneOffset.UTC));
    byte[] body = "{\"event\":\"charge.success\"}".getBytes(StandardCharsets.UTF_8);
    String t = String.valueOf(now.getEpochSecond());
    String signature =
        HexFormat.of()
            .formatHex(
                WebhookVerifier.hmac(
                    signing,
                    (t + "." + new String(body, StandardCharsets.UTF_8))
                        .getBytes(StandardCharsets.UTF_8)));
    String header = "t=" + t + ",v1=whk_test:" + signature;
    assertDoesNotThrow(() -> verifier.verify(body, header, null));
    assertThrows(DomainFailure.class, () -> verifier.verify("{}".getBytes(), header, null));
    assertThrows(
        DomainFailure.class,
        () ->
            verifier.verify(
                body, "t=" + (now.getEpochSecond() - 301) + ",v1=whk_test:" + signature, null));
    assertThrows(
        DomainFailure.class,
        () -> verifier.verify(body, "t=" + t + ",t=" + t + ",v1=whk_test:" + signature, null));
  }

  @Test
  void invalidModernSignatureCannotDowngradeToLegacy() {
    String key = "sk_test_fixture_not_a_real_key";
    byte[] body = "{}".getBytes();
    String old = HexFormat.of().formatHex(WebhookVerifier.hmac(key, body));
    var verifier = new WebhookVerifier(signing, key, true, "paystack-test", Clock.fixed(now, ZoneOffset.UTC));
    assertDoesNotThrow(() -> verifier.verify(body, null, old));
    assertThrows(DomainFailure.class, () -> verifier.verify(body, "t=bad,v1=whk_x:bad", old));
    assertThrows(
        DomainFailure.class,
        () ->
            new WebhookVerifier(signing, key, false, "paystack-test", Clock.fixed(now, ZoneOffset.UTC))
                .verify(body, null, old));
    assertThrows(DomainFailure.class, () -> verifier.verify(body, null, null));
    assertThrows(DomainFailure.class, () -> verifier.verify("changed".getBytes(), null, old));
    assertThrows(DomainFailure.class, () -> new WebhookVerifier(signing, key, true, "fake", Clock.fixed(now, ZoneOffset.UTC)).verify(body, null, old));
    assertThrows(DomainFailure.class, () -> new WebhookVerifier(signing, "sk_live_fixture", true, "paystack-test", Clock.fixed(now, ZoneOffset.UTC)).verify(body, null, old));
  }

  @Test
  void exactNgnScaleAndRange() {
    assertEquals(1000, Money.minor(new BigDecimal("10.00")));
    for (String bad : List.of("0", "-1", "0.001", "999999999999999999999999"))
      assertThrows(DomainFailure.class, () -> Money.minor(new BigDecimal(bad)));
    assertEquals(new BigDecimal("10.00"), Money.major(1000));
  }

  @Test
  void documentedMetadataRoundTripBindsInitializationAndVerification() throws Exception {
    var json = tools.jackson.databind.json.JsonMapper.builder().build();
    var initialized = new java.util.concurrent.atomic.AtomicReference<String>();
    var returnedMetadata = new java.util.concurrent.atomic.AtomicReference<Object>();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    String ref = "PF-" + UUID.randomUUID();
    server.createContext(
        "/transaction/initialize",
        e -> {
          var request = json.readTree(e.getRequestBody().readAllBytes());
          assertEquals(1000, request.path("amount").asLong());
          assertEquals("NGN", request.path("currency").asText());
          assertEquals("http://localhost:5173/", request.path("callback_url").asText());
          initialized.set(request.path("metadata").asText());
          returnedMetadata.set(json.readTree(initialized.get()));
          byte[] body =
              json.writeValueAsBytes(
                  Map.of(
                      "status",
                      true,
                      "data",
                      Map.of(
                          "reference",
                          ref,
                          "authorization_url",
                          "https://checkout.paystack.com/fixture")));
          e.sendResponseHeaders(200, body.length);
          e.getResponseBody().write(body);
          e.close();
        });
    server.createContext(
        "/transaction/verify/",
        e -> {
          byte[] body =
              json.writeValueAsBytes(
                  Map.of(
                      "status",
                      true,
                      "data",
                      Map.of(
                          "domain",
                          "test",
                          "reference",
                          ref,
                          "amount",
                          1000,
                          "currency",
                          "NGN",
                          "status",
                          "success",
                          "id",
                          123,
                          "customer",
                          Map.of("email", "fixture@example.test"),
                          "metadata",
                          returnedMetadata.get())));
          e.sendResponseHeaders(200, body.length);
          e.getResponseBody().write(body);
          e.close();
        });
    server.start();
    try {
      var provider =
          new HttpPaystack(
              "sk_test_fixture_not_a_real_key",
              "integration-fixture",
              "http://localhost:" + server.getAddress().getPort(),
              HttpClient.newHttpClient(), false, "http://localhost:5173/");
      assertFalse(provider.initialize(ref, 1000, "fixture@example.test").simulated());
      assertEquals("integration-fixture", provider.verify(ref).integration());
      returnedMetadata.set(initialized.get());
      assertEquals(1000, provider.verify(ref).amountMinor());
      returnedMetadata.set(Map.of("payflowIntegration", "other", "payflowReference", ref));
      assertThrows(DomainFailure.class, () -> provider.verify(ref));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void callbackUrlRejectsUnsafeDestinations() {
    var client = HttpClient.newHttpClient();
    for (String url : List.of("http://example.com/", "https://user@example.com/", "https://example.com/#fragment"))
      assertThrows(IllegalArgumentException.class, () -> new HttpPaystack("sk_test_fixture", "1", "http://localhost", client, false, url));
  }

  @Test
  void documentedTransferAndBankContractsAreTestOnlyAndAcknowledgementIsNotFinal()
      throws Exception {
    var json = tools.jackson.databind.json.JsonMapper.builder().build();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    String ref = "pw-" + UUID.randomUUID();
    var posts = new AtomicInteger();
    server.createContext(
        "/bank/resolve",
        e -> {
          byte[] body =
              json.writeValueAsBytes(
                  Map.of(
                      "status",
                      true,
                      "data",
                      Map.of("account_number", "0000000000", "account_name", "Fixture account")));
          e.sendResponseHeaders(200, body.length);
          e.getResponseBody().write(body);
          e.close();
        });
    server.createContext(
        "/transferrecipient",
        e -> {
          var request = json.readTree(e.getRequestBody().readAllBytes());
          assertEquals("nuban", request.path("type").asText());
          byte[] body =
              json.writeValueAsBytes(
                  Map.of(
                      "status",
                      true,
                      "data",
                      Map.of(
                          "domain",
                          "test",
                          "integration",
                          1,
                          "currency",
                          "NGN",
                          "active",
                          true,
                          "recipient_code",
                          "RCP_FIXTURE",
                          "details",
                          Map.of("account_number", "0000000000", "bank_code", "058"))));
          e.sendResponseHeaders(200, body.length);
          e.getResponseBody().write(body);
          e.close();
        });
    server.createContext(
        "/transfer",
        e -> {
          Object response;
          if (e.getRequestMethod().equals("POST")) {
            posts.incrementAndGet();
            var request = json.readTree(e.getRequestBody().readAllBytes());
            assertEquals("balance", request.path("source").asText());
            assertEquals(ref, request.path("reference").asText());
            response =
                Map.of(
                    "status",
                    true,
                    "data",
                    Map.of("status", "success", "transfer_code", "TRF_FIXTURE"));
          } else
            response =
                Map.of(
                    "status",
                    true,
                    "data",
                    Map.of(
                        "domain",
                        "test",
                        "integration",
                        1,
                        "reference",
                        ref,
                        "amount",
                        123,
                        "currency",
                        "NGN",
                        "status",
                        "success",
                        "transfer_code",
                        "TRF_FIXTURE",
                        "recipient",
                        Map.of("recipient_code", "RCP_FIXTURE")));
          byte[] body = json.writeValueAsBytes(response);
          e.sendResponseHeaders(200, body.length);
          e.getResponseBody().write(body);
          e.close();
        });
    server.start();
    try {
      var provider =
          new HttpPaystack(
              "sk_test_fixture_not_a_real_key",
              "1",
              "http://localhost:" + server.getAddress().getPort(),
              HttpClient.newHttpClient(), true, "");
      assertEquals("RCP_FIXTURE", provider.createRecipient("0000000000", "058").code());
      assertEquals("pending", provider.initiateTransfer(ref, 123, "RCP_FIXTURE").status());
      var result = provider.verifyTransfer(ref);
      assertTrue(result.testDomain());
      assertEquals("success", result.status());
      assertEquals(123, result.amountMinor());
      assertEquals(1, posts.get());
      assertThrows(
          DomainFailure.class,
          () ->
              new HttpPaystack("sk_test_fixture_not_a_real_key", "1")
                  .initiateTransfer(ref, 123, "RCP_FIXTURE"));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void realProviderRequiresTestCredentialsAndVerifiesTestDomain() throws Exception {
    assertThrows(IllegalArgumentException.class, () -> new HttpPaystack("sk_live_forbidden", "1"));
    var calls = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    String ref = "PF-" + UUID.randomUUID();
    server.createContext(
        "/transaction/verify/",
        e -> {
          calls.incrementAndGet();
          String body =
              "{\"status\":true,\"data\":{\"domain\":\"live\",\"reference\":\""
                  + ref
                  + "\",\"amount\":1000}}";
          byte[] b = body.getBytes(StandardCharsets.UTF_8);
          e.sendResponseHeaders(200, b.length);
          e.getResponseBody().write(b);
          e.close();
        });
    server.start();
    try {
      var provider =
          new HttpPaystack(
              "sk_test_fixture_not_a_real_key",
              "1",
              "http://localhost:" + server.getAddress().getPort(),
              HttpClient.newHttpClient(), false, "");
      assertThrows(DomainFailure.class, () -> provider.verify(ref));
      assertEquals(1, calls.get());
    } finally {
      server.stop(0);
    }
  }

  @Test
  void bankNameEnquiryTreatsUnknownAccountsAsAnswersNotOutages() throws Exception {
    var calls = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/bank/resolve",
        e -> {
          calls.incrementAndGet();
          String query = e.getRequestURI().getQuery();
          boolean known = query.contains("account_number=0123456789");
          int status = known ? 200 : query.contains("account_number=1111111111") ? 429
              : query.contains("account_number=2222222222") ? 500 : 422;
          String body = known
              ? "{\"status\":true,\"data\":{\"account_number\":\"0123456789\",\"account_name\":\"ADA OKAFOR\"}}"
              : "{\"status\":false,\"message\":\"Could not resolve account name.\"}";
          byte[] b = body.getBytes(StandardCharsets.UTF_8);
          e.sendResponseHeaders(status, b.length);
          e.getResponseBody().write(b);
          e.close();
        });
    server.start();
    try {
      var provider =
          new HttpPaystack(
              "sk_test_fixture_not_a_real_key",
              "1",
              "http://localhost:" + server.getAddress().getPort(),
              HttpClient.newHttpClient(), false, "");
      // Lookup works without Transfers enabled.
      var account = provider.resolveAccount("0123456789", "058");
      assertEquals("ADA OKAFOR", account.accountName());
      assertFalse(account.simulated());
      // Several unknown numbers: each is one call, a 404, and never opens the circuit breaker.
      for (int i = 0; i < 4; i++) {
        var miss = assertThrows(DomainFailure.class, () -> provider.resolveAccount("9999999999", "058"));
        assertEquals(404, miss.status.value());
      }
      assertEquals("ADA OKAFOR", provider.resolveAccount("0123456789", "058").accountName());
      assertEquals(6, calls.get());
      assertThrows(DomainFailure.class, () -> provider.resolveAccount("12345", "058"));
      assertEquals(6, calls.get());
      // The daily lookup limit is its own answer: one call, 429, no retry.
      var limited = assertThrows(DomainFailure.class, () -> provider.resolveAccount("1111111111", "058"));
      assertEquals(429, limited.status.value());
      assertEquals("LOOKUP_LIMIT_REACHED", limited.code);
      assertEquals(7, calls.get());
      // A real provider error is still unavailable, but a lookup is never retried.
      var down = assertThrows(DomainFailure.class, () -> provider.resolveAccount("2222222222", "058"));
      assertEquals(503, down.status.value());
      assertEquals(8, calls.get());
    } finally {
      server.stop(0);
    }
  }
}
