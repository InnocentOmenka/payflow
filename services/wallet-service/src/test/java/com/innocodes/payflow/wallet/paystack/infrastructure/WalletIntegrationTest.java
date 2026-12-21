package com.innocodes.payflow.wallet.paystack.infrastructure;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.payout.api.PayoutController;
import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.ledger.application.WalletAccounting;
import com.innocodes.payflow.wallet.merchant.application.MerchantDirectory;
import com.innocodes.payflow.wallet.transfer.application.WalletOperations;
import com.innocodes.payflow.wallet.funding.application.FundingWorkflow;
import com.innocodes.payflow.wallet.payout.application.PayoutWorkflow;
import com.innocodes.payflow.wallet.guardian.application.Guardian;
import com.innocodes.payflow.wallet.paystack.PaystackProvider;

import static org.junit.jupiter.api.Assertions.*;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.*;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
    classes = com.innocodes.payflow.wallet.WalletApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "payflow.rate-limit.enabled=false",
      "spring.kafka.admin.auto-create=false",
      "payflow.outbox.enabled=false"
    })
@Testcontainers
class WalletIntegrationTest {
  @Container static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:17");

  @Container
  static GenericContainer<?> redis =
      new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

  static final String ISSUER = "https://identity.test/realms/payflow";
  static final RSAKey KEY;
  static final HttpServer JWKS;

  static {
    try {
      KEY = new RSAKeyGenerator(2048).keyID("wallet-test").generate();
      JWKS = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      JWKS.createContext(
          "/keys",
          e -> {
            byte[] body = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type", "application/json");
            e.sendResponseHeaders(200, body.length);
            e.getResponseBody().write(body);
            e.close();
          });
      JWKS.start();
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  /** Stand-in for the private Python assistant: replays scripted turns and records requests. */
  static final Deque<String> AI_RESPONSES = new ConcurrentLinkedDeque<>();
  static final List<String> AI_REQUESTS = new CopyOnWriteArrayList<>();
  static final List<String> AI_TOKENS = new CopyOnWriteArrayList<>();
  static final String AI_TOKEN = "assistant-service-token-for-tests-0123456789";
  static final HttpServer AI;

  static {
    try {
      AI = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      AI.createContext(
          "/api/v1/assistant/turn",
          e -> {
            AI_REQUESTS.add(new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            AI_TOKENS.add(e.getRequestHeaders().getFirst("X-Service-Token"));
            String next = AI_RESPONSES.poll();
            byte[] body = (next == null ? "{}" : next).getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type", "application/json");
            e.sendResponseHeaders(next == null ? 500 : 200, body.length);
            e.getResponseBody().write(body);
            e.close();
          });
      AI.start();
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry p) {
    p.add("payflow.assistant.url", () -> "http://127.0.0.1:" + AI.getAddress().getPort());
    p.add("payflow.assistant.service-token", () -> AI_TOKEN);
    p.add("spring.datasource.url", pg::getJdbcUrl);
    p.add("spring.datasource.username", pg::getUsername);
    p.add("spring.datasource.password", pg::getPassword);
    p.add("spring.data.redis.host", redis::getHost);
    p.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    p.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
    p.add(
        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
        () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/keys");
  }

  @Autowired CustomerService customers;
  @Autowired WalletOperations operations;
  @Autowired WalletAccounting accounting;
  @Autowired FundingWorkflow funding;
  @Autowired FakePaystack fake;
  @Autowired PayoutWorkflow payouts;
  @Autowired Guardian guardian;
  @Autowired MerchantDirectory merchants;
  @Autowired JdbcTemplate db;

  @Autowired
  @org.springframework.beans.factory.annotation.Qualifier("auditJdbc")
  JdbcTemplate auditDb;

  @Autowired
  @org.springframework.beans.factory.annotation.Qualifier("auditTransactionManager")
  PlatformTransactionManager auditTx;

  @Autowired PlatformTransactionManager tx;
  @Autowired StringRedisTemplate cache;
  @Autowired WebServerApplicationContext web;

  @BeforeEach
  void isolated() {
    assertTrue(pg.isRunning());
    db.execute("TRUNCATE customers,risk_rules,wallet_outbox,webhook_receipts,audit_events CASCADE");
    db.update("INSERT INTO risk_rules VALUES(1,10000000,1000000,1000,true,now())");
    db.update(
        "INSERT INTO accounts(id,bucket,normal_side,allow_negative)"
            + " VALUES(?,'CLEARING','DEBIT',true)",
        WalletAccounting.CLEARING);
    fake.clear();
    AI_RESPONSES.clear();
    AI_REQUESTS.clear();
    AI_TOKENS.clear();
    cache.execute(
        (org.springframework.data.redis.core.RedisCallback<Object>)
            c -> {
              c.serverCommands().flushDb();
              return null;
            });
  }

  @AfterAll
  static void close() {
    JWKS.stop(0);
    AI.stop(0);
  }

  Jwt user(String name) {
    return Jwt.withTokenValue("unit-only")
        .header("alg", "RS256")
        .issuer(ISSUER)
        .subject(name)
        .build();
  }

  UUID register(Jwt user) {
    customers.register(user, user.getSubject(), user.getSubject() + "@example.test");
    return (UUID) customers.wallets(user).getFirst().get("id");
  }

  UUID fund(Jwt user, UUID wallet, long amount) {
    var t =
        funding.initialize(
            user, "fund-key-" + UUID.randomUUID(), "fund-ref-" + UUID.randomUUID(), wallet, amount);
    fake.settle((String) t.get("provider_reference"), true);
    funding.verify(user, (UUID) t.get("id"));
    return (UUID) t.get("id");
  }

  long available(UUID wallet) {
    return db.queryForObject(
        "SELECT balance FROM accounts WHERE wallet_id=? AND bucket='AVAILABLE'",
        Long.class,
        wallet);
  }

  @Test
  void profileProvisioningIsIdempotentAndScoped() {
    var a = user("alice");
    UUID wallet = register(a);
    register(a);
    assertEquals(1, customers.wallets(a).size());
    var b = user("bob");
    register(b);
    assertThrows(DomainFailure.class, () -> customers.wallet(b, wallet));
    assertEquals(0, available(wallet));
  }

  @Test
  void fundingTransferAndImmutableBalancedLedger() {
    Jwt a = user("alice"), b = user("bob");
    UUID source = register(a), dest = register(b);
    fund(a, source, 10000);
    var t = operations.transfer(a, "transfer-key-1", "transfer-ref-1", source, dest, 2500, false);
    assertEquals("SUCCESSFUL", t.get("status"));
    assertEquals(7500, available(source));
    assertEquals(2500, available(dest));
    assertTrue(accounting.reconcile().isEmpty());
    assertThrows(Exception.class, () -> db.update("UPDATE postings SET amount=amount+1"));
    assertThrows(Exception.class, () -> db.update("DELETE FROM journals"));
  }

  @Test
  void duplicateFundingWebhookAndCallbackCreditOnce() {
    var a = user("alice");
    UUID wallet = register(a);
    var t = funding.initialize(a, "fund-key-1", "fund-ref-1", wallet, 1000);
    String ref = (String) t.get("provider_reference");
    fake.settle(ref, true);
    byte[] event =
        ("{\"event\":\"charge.success\",\"data\":{\"id\":123,\"reference\":\"" + ref + "\"}}")
            .getBytes(StandardCharsets.UTF_8);
    funding.webhook(event);
    funding.verify(a, (UUID) t.get("id"));
    funding.webhook(event);
    assertEquals(1000, available(wallet));
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM journals WHERE transaction_id=?", Integer.class, t.get("id")));
    assertEquals(1, db.queryForObject("SELECT count(*) FROM webhook_receipts", Integer.class));
  }

  @Test
  void unverifiedPendingOrMismatchedProviderCannotCredit() {
    var a = user("alice");
    UUID wallet = register(a);
    var t = funding.initialize(a, "fund-key-1", "fund-ref-1", wallet, 1000);
    funding.verify(a, (UUID) t.get("id"));
    assertEquals(0, available(wallet));
    String ref = (String) t.get("provider_reference");
    fake.store(
        new PaystackProvider.Result(
            ref, 999, "NGN", "success", "FAKE", "alice@example.test", "bad", true));
    assertThrows(DomainFailure.class, () -> funding.verify(a, (UUID) t.get("id")));
    assertEquals(0, available(wallet));
  }

  @Test
  void concurrentWithdrawalsNeverOverspend() throws Exception {
    var a = user("alice");
    UUID source = register(a);
    fund(a, source, 10000);
    var pool = Executors.newFixedThreadPool(10);
    var start = new CountDownLatch(1);
    var futures = new ArrayList<Future<Boolean>>();
    for (int i = 0; i < 20; i++) {
      final int n = i;
      futures.add(
          pool.submit(
              () -> {
                start.await();
                try {
                  return operations
                      .withdraw(a, "withdraw-key-" + n, "withdraw-ref-" + n, source, 3000)
                      .get("status")
                      .equals("PENDING");
                } catch (DomainFailure insufficient) {
                  return false;
                }
              }));
    }
    start.countDown();
    int success = 0;
    for (var f : futures) if (f.get(20, TimeUnit.SECONDS)) success++;
    pool.shutdownNow();
    assertEquals(3, success);
    assertEquals(1000, available(source));
    assertEquals(
        9000,
        db.queryForObject(
            "SELECT balance FROM accounts WHERE wallet_id=? AND bucket='RESERVED'",
            Long.class,
            source));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void concurrentIdempotencyProducesOneTransfer() throws Exception {
    Jwt a = user("alice"), b = user("bob");
    UUID source = register(a), dest = register(b);
    fund(a, source, 10000);
    var pool = Executors.newFixedThreadPool(8);
    var futures = new ArrayList<Future<Map<String, Object>>>();
    for (int i = 0; i < 8; i++)
      futures.add(
          pool.submit(
              () ->
                  operations.transfer(
                      a, "same-key-123", "same-ref-123", source, dest, 1000, false)));
    var ids = new HashSet<Object>();
    for (var f : futures) ids.add(f.get(20, TimeUnit.SECONDS).get("id"));
    pool.shutdownNow();
    assertEquals(1, ids.size());
    assertEquals(9000, available(source));
    assertEquals(1000, available(dest));
    assertThrows(
        DomainFailure.class,
        () -> operations.transfer(a, "same-key-123", "same-ref-123", source, dest, 2000, false));
  }

  @Test
  void opposingTransfersUseOrderedLocks() throws Exception {
    Jwt a = user("alice"), b = user("bob");
    UUID source = register(a), dest = register(b);
    fund(a, source, 10000);
    fund(b, dest, 10000);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var left =
          pool.submit(
              () ->
                  operations.transfer(
                      a, "left-key-123", "left-ref-123", source, dest, 1000, false));
      var right =
          pool.submit(
              () ->
                  operations.transfer(
                      b, "right-key-123", "right-ref-123", dest, source, 1000, false));
      assertEquals("SUCCESSFUL", left.get(15, TimeUnit.SECONDS).get("status"));
      assertEquals("SUCCESSFUL", right.get(15, TimeUnit.SECONDS).get("status"));
    }
    assertEquals(10000, available(source));
    assertEquals(10000, available(dest));
  }

  @Test
  void reversalsAndPayoutReserveReleaseAreIdempotent() {
    Jwt a = user("alice"), b = user("bob");
    UUID source = register(a), dest = register(b);
    fund(a, source, 10000);
    var t = operations.transfer(a, "move-key-1", "move-ref-1", source, dest, 2000, false);
    operations.reverse(user("admin"), (UUID) t.get("id"), "reverse-key-1", "reverse-ref-1");
    assertEquals(10000, available(source));
    assertThrows(
        DomainFailure.class,
        () ->
            operations.reverse(
                user("admin"), (UUID) t.get("id"), "reverse-key-2", "reverse-ref-2"));
    var w = operations.withdraw(a, "payout-key-1", "payout-ref-1", source, 1000);
    operations.finishWithdrawal((UUID) w.get("id"), false, true);
    operations.finishWithdrawal((UUID) w.get("id"), false, true);
    assertEquals(10000, available(source));
    assertTrue(accounting.reconcile().isEmpty());
  }

  static String toolCalls(String... calls) {
    return "{\"type\":\"tool_calls\",\"tool_calls\":[" + String.join(",", calls) + "],\"model\":\"m\",\"usage\":{}}";
  }

  static String call(String id, String name, String arguments) {
    return "{\"id\":\"" + id + "\",\"name\":\"" + name + "\",\"arguments\":" + arguments + "}";
  }

  @Test
  void assistantRunsToolsAsTheAuthenticatedCustomerOnly() throws Exception {
    Jwt alice = user("alice"), bob = user("bob");
    UUID aliceWallet = register(alice), bobWallet = register(bob);
    fund(alice, aliceWallet, 10000);
    fund(bob, bobWallet, 7777);
    String aliceRef = (String) operations.history(alice, 0, 1, null).getFirst().get("reference");
    AI_RESPONSES.add(toolCalls(call("c1", "get_wallet_balance", "{}"), call("c2", "list_recent_transactions", "{\"limit\":5}")));
    AI_RESPONSES.add("{\"type\":\"answer\",\"answer\":\"You have ₦100.00 [kb:statuses-1]\","
        + "\"citations\":[{\"id\":\"statuses-1\",\"title\":\"Statuses\"}],\"model\":\"m\",\"usage\":{}}");

    var response = request("POST", "/customers/assistant", "{\"message\":\"What is my balance?\"}",
        token("alice", "CUSTOMER", "payflow-wallet-api"));

    assertEquals(200, response.statusCode());
    assertTrue(response.body().contains("You have ₦100.00") && response.body().contains("statuses-1"));
    assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
    assertEquals(List.of(AI_TOKEN, AI_TOKEN), AI_TOKENS);
    String toolResults = AI_REQUESTS.get(1);
    assertTrue(toolResults.contains("₦100.00"), toolResults);  // pre-formatted, not kobo
    assertTrue(toolResults.contains(aliceRef) && toolResults.contains("\\\"direction\\\":\\\"IN\\\""));
    assertFalse(toolResults.contains("₦77.77"));  // never another customer's data
    assertFalse(toolResults.contains(aliceWallet.toString()));  // minimised: no wallet ids
    assertFalse(toolResults.contains("@example.test"));  // no emails
  }

  @Test
  void assistantRefusesOffListToolsAndBoundsTheLoop() throws Exception {
    register(user("alice"));
    String alice = token("alice", "CUSTOMER", "payflow-wallet-api");
    String ask = "{\"message\":\"Send 5000 to bob\"}";

    AI_RESPONSES.add(toolCalls(call("c1", "send_money", "{\"to\":\"bob\"}")));
    var refused = request("POST", "/customers/assistant", ask, alice);
    assertEquals(503, refused.statusCode());
    assertTrue(refused.body().contains("ASSISTANT_UNAVAILABLE"));
    assertEquals(1, AI_REQUESTS.size());

    AI_REQUESTS.clear();
    for (int i = 0; i < 10; i++) AI_RESPONSES.add(toolCalls(call("c" + i, "get_wallet_balance", "{}")));
    assertEquals(503, request("POST", "/customers/assistant", ask, alice).statusCode());
    assertEquals(5, AI_REQUESTS.size());  // stops at the call limit

    assertEquals(401, request("POST", "/customers/assistant", ask, null).statusCode());
    assertEquals(400, request("POST", "/customers/assistant", "{\"message\":\"\"}", alice).statusCode());
    String badHistory = "{\"message\":\"hi\",\"history\":[{\"role\":\"assistant\",\"content\":\"x\"}]}";
    assertEquals(400, request("POST", "/customers/assistant", badHistory, alice).statusCode());
  }

  @Test
  void merchantPaymentsRequireAnActiveAdminMappedMerchant() {
    Jwt a = user("alice"), b = user("bob"), admin = user("admin");
    UUID source = register(a), dest = register(b);
    fund(a, source, 10000);
    assertThrows(
        DomainFailure.class,
        () -> operations.transfer(a, "merchant-key-1", "merchant-ref-1", source, dest, 1000, true));
    merchants.map(admin, "shop-001", "Bob Shop", dest);
    operations.transfer(a, "merchant-key-1", "merchant-ref-1", source, dest, 1000, true);
    assertEquals(1000, available(dest));
    // Suspension after lookup is enforced again at submission.
    merchants.status(admin, "SHOP-001", "SUSPENDED");
    assertThrows(
        DomainFailure.class,
        () -> operations.transfer(a, "merchant-key-2", "merchant-ref-2", source, dest, 1000, true));
    assertEquals(1000, available(dest));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void merchantDirectoryIsAdminCuratedAndConcealed() throws Exception {
    Jwt alice = user("alice"), bob = user("bob"), carol = user("carol"), admin = user("admin");
    register(alice);
    UUID bobWallet = register(bob), carolWallet = register(carol), adminWallet = register(admin);
    String aliceToken = token("alice", "CUSTOMER", "payflow-wallet-api");
    String bobToken = token("bob", "CUSTOMER", "payflow-wallet-api");
    String adminToken = token("admin", "ADMIN", "payflow-wallet-api");
    String mapBob =
        "{\"code\":\"shop-001\",\"displayName\":\"Bob Shop\",\"walletId\":\"" + bobWallet + "\"}";

    assertEquals(403, request("POST", "/admin/merchants", mapBob, aliceToken).statusCode());
    var mapped = request("POST", "/admin/merchants", mapBob, adminToken);
    assertEquals(201, mapped.statusCode());
    assertTrue(mapped.body().contains("\"code\":\"SHOP-001\""));
    assertEquals(409, request("POST", "/admin/merchants", mapBob, adminToken).statusCode());
    String reuseCode =
        "{\"code\":\"SHOP-001\",\"displayName\":\"Carol\",\"walletId\":\"" + carolWallet + "\"}";
    assertEquals(409, request("POST", "/admin/merchants", reuseCode, adminToken).statusCode());
    String own =
        "{\"code\":\"ADMIN-SHOP\",\"displayName\":\"Mine\",\"walletId\":\"" + adminWallet + "\"}";
    assertTrue(request("POST", "/admin/merchants", own, adminToken).body().contains("SELF_MAPPING_FORBIDDEN"));

    var found = request("POST", "/merchant-payments/resolve", "{\"code\":\"Shop-001\"}", aliceToken);
    assertEquals(200, found.statusCode());
    assertEquals("no-store", found.headers().firstValue("Cache-Control").orElse(""));
    assertTrue(found.body().contains(bobWallet.toString()));
    assertTrue(found.body().contains("Bob Shop"));
    assertFalse(found.body().contains("email"));
    assertEquals(401, request("POST", "/merchant-payments/resolve", "{\"code\":\"SHOP-001\"}", null).statusCode());
    assertEquals(400, request("POST", "/merchant-payments/resolve", "{\"code\":\"!!\"}", aliceToken).statusCode());
    assertEquals(404, request("POST", "/merchant-payments/resolve", "{\"code\":\"SHOP-001\"}", bobToken).statusCode());
    assertEquals(404, request("POST", "/merchant-payments/resolve", "{\"code\":\"NOBODY\"}", aliceToken).statusCode());

    assertEquals(200, request("POST", "/admin/merchants/SHOP-001/SUSPENDED", null, adminToken).statusCode());
    assertEquals(404, request("POST", "/merchant-payments/resolve", "{\"code\":\"SHOP-001\"}", aliceToken).statusCode());
    assertEquals(
        List.of("MERCHANT_MAPPED", "MERCHANT_SUSPENDED"),
        db.queryForList("SELECT action FROM audit_events WHERE target='SHOP-001' ORDER BY created_at", String.class));
  }

  @Test
  void suspensionAndGuardianFailClosed() {
    var a = user("alice");
    UUID wallet = register(a);
    customers.status(user("admin"), customers.id(a, false), "SUSPENDED");
    assertThrows(
        DomainFailure.class,
        () -> operations.withdraw(a, "blocked-key-1", "blocked-ref-1", wallet, 10));
    customers.status(user("admin"), customers.id(a, false), "ACTIVE");
    db.update("INSERT INTO risk_rules VALUES(2,1000,500,2,true,now())");
    assertEquals("BLOCK", guardian.assess(customers.id(a, true), "high-amount", 1001).decision());
    assertEquals("REVIEW", guardian.assess(customers.id(a, true), "review-amount", 600).decision());
  }

  @Test
  void databaseRejectsUnbalancedJournal() {
    var a = user("alice");
    UUID wallet = register(a);
    var t = operations.funding(a, "fund-key-1", "fund-ref-1", wallet, 100);
    assertThrows(
        Exception.class,
        () ->
            new TransactionTemplate(tx)
                .executeWithoutResult(
                    s -> {
                      UUID j = UUID.randomUUID();
                      db.update(
                          "INSERT INTO journals(id,transaction_id,phase) VALUES(?,?,'BAD')",
                          j,
                          t.get("id"));
                      db.update(
                          "INSERT INTO postings(id,journal_id,account_id,side,amount)"
                              + " VALUES(?,?,?,'DEBIT',100)",
                          UUID.randomUUID(),
                          j,
                          WalletAccounting.CLEARING);
                    }));
  }

  @Test
  void handleLookupIsOptInUniqueAndHidesIneligibleCustomers() throws Exception {
    Jwt alice = user("alice"), bob = user("bob");
    UUID aliceWallet = register(alice), bobWallet = register(bob);
    String aliceToken = token("alice", "CUSTOMER", "payflow-wallet-api");
    String bobToken = token("bob", "CUSTOMER", "payflow-wallet-api");
    var beforeHandle = request("GET", "/customers", null, bobToken);
    assertEquals(200, beforeHandle.statusCode());
    assertTrue(beforeHandle.body().contains("\"handle\":null"));
    assertEquals(401, request("POST", "/customers/recipients/resolve", "{\"handle\":\"bob_123\"}", null).statusCode());
    assertEquals(200, request("PUT", "/customers/handle", "{\"handle\":\"Bob_123\"}", bobToken).statusCode());
    var profile = request("GET", "/customers", null, bobToken);
    assertEquals(200, profile.statusCode());
    assertTrue(profile.body().contains("\"handle\":\"bob_123\""));
    var result = request("POST", "/customers/recipients/resolve", "{\"handle\":\"BOB_123\"}", aliceToken);
    assertEquals(200, result.statusCode());
    assertTrue(result.body().contains(bobWallet.toString()));
    assertFalse(result.body().contains("email"));
    assertEquals(404, request("POST", "/customers/recipients/resolve", "{\"handle\":\"bob_123\"}", bobToken).statusCode());
    assertEquals(404, request("POST", "/customers/recipients/resolve", "{\"handle\":\"nobody_123\"}", aliceToken).statusCode());
    assertEquals(409, request("PUT", "/customers/handle", "{\"handle\":\"BOB_123\"}", aliceToken).statusCode());
    assertEquals(400, request("PUT", "/customers/handle", "{\"handle\":\"bad!\"}", aliceToken).statusCode());
    customers.status(user("admin"), customers.id(bob, false), "SUSPENDED");
    assertEquals(404, request("POST", "/customers/recipients/resolve", "{\"handle\":\"bob_123\"}", aliceToken).statusCode());
    assertNotEquals(aliceWallet, bobWallet);
  }

  @Test
  void phoneNumberBecomesAnAccountNumberForNameEnquiry() throws Exception {
    Jwt alice = user("alice"), bob = user("bob");
    register(alice);
    UUID bobWallet = register(bob);
    String aliceToken = token("alice", "CUSTOMER", "payflow-wallet-api");
    String bobToken = token("bob", "CUSTOMER", "payflow-wallet-api");
    var set = request("PUT", "/customers/phone", "{\"phone\":\"0803 123 4567\"}", bobToken);
    assertEquals(200, set.statusCode());
    assertTrue(set.body().contains("\"phone\":\"+2348031234567\""));
    assertTrue(set.body().contains("\"account_number\":\"8031234567\""));
    assertTrue(request("GET", "/customers", null, bobToken).body().contains("\"account_number\":\"8031234567\""));
    // Same number in another form is idempotent; a different number cannot replace it.
    assertEquals(200, request("PUT", "/customers/phone", "{\"phone\":\"+2348031234567\"}", bobToken).statusCode());
    assertEquals(409, request("PUT", "/customers/phone", "{\"phone\":\"08099999999\"}", bobToken).statusCode());
    assertEquals(409, request("PUT", "/customers/phone", "{\"phone\":\"08031234567\"}", aliceToken).statusCode());
    assertEquals(400, request("PUT", "/customers/phone", "{\"phone\":\"01234567890\"}", aliceToken).statusCode());
    for (String query : new String[] {"8031234567", "08031234567", "+234 803 123 4567"}) {
      var found = request("POST", "/customers/recipients/resolve", "{\"recipient\":\"" + query + "\"}", aliceToken);
      assertEquals(200, found.statusCode(), query);
      assertTrue(found.body().contains(bobWallet.toString()), query);
      assertTrue(found.body().contains("\"account_number\":\"8031234567\""), query);
      assertFalse(found.body().contains("email"), query);
      assertFalse(found.body().contains("\"id\""), query);
    }
    assertEquals(200, request("PUT", "/customers/handle", "{\"handle\":\"bob_123\"}", bobToken).statusCode());
    assertEquals(200, request("POST", "/customers/recipients/resolve", "{\"recipient\":\"Bob_123\"}", aliceToken).statusCode());
    assertEquals(404, request("POST", "/customers/recipients/resolve", "{\"recipient\":\"08031234567\"}", bobToken).statusCode());
    assertEquals(404, request("POST", "/customers/recipients/resolve", "{\"recipient\":\"8070000000\"}", aliceToken).statusCode());
    assertEquals(400, request("POST", "/customers/recipients/resolve", "{}", aliceToken).statusCode());
    // A handle needs a letter, so nobody can register a handle that looks like someone's number.
    assertEquals(400, request("PUT", "/customers/handle", "{\"handle\":\"8031234567\"}", aliceToken).statusCode());
    assertEquals(
        Integer.valueOf(6),
        db.queryForObject("SELECT count(*) FROM audit_events WHERE action='RECIPIENT_LOOKUP'", Integer.class));
    assertEquals(
        Integer.valueOf(2),
        db.queryForObject(
            "SELECT count(*) FROM audit_events WHERE action='RECIPIENT_LOOKUP' AND target='not-found'", Integer.class));
  }

  @Test
  void bankAccountNameEnquiryUsesTheProviderAndIsAudited() throws Exception {
    register(user("alice"));
    String aliceToken = token("alice", "CUSTOMER", "payflow-wallet-api");
    var found = request(
        "POST", "/withdrawal-recipients/resolve", "{\"accountNumber\":\"0123456789\",\"bankCode\":\"058\"}", aliceToken);
    assertEquals(200, found.statusCode());
    assertTrue(found.body().contains("\"account_name\":\"SIMULATED ACCOUNT 6789\""));
    assertTrue(found.body().contains("\"simulated\":true"));
    assertEquals(404, request(
        "POST", "/withdrawal-recipients/resolve", "{\"accountNumber\":\"0001112222\",\"bankCode\":\"058\"}", aliceToken).statusCode());
    assertEquals(400, request(
        "POST", "/withdrawal-recipients/resolve", "{\"accountNumber\":\"12345\",\"bankCode\":\"058\"}", aliceToken).statusCode());
    assertEquals(401, request(
        "POST", "/withdrawal-recipients/resolve", "{\"accountNumber\":\"0123456789\",\"bankCode\":\"058\"}", null).statusCode());
    assertEquals(404, request(
        "POST", "/withdrawal-recipients/resolve", "{\"accountNumber\":\"0123456789\",\"bankCode\":\"058\"}",
        token("stranger", "CUSTOMER", "payflow-wallet-api")).statusCode());
    assertEquals(
        List.of("BANK_ACCOUNT_LOOKUP", "BANK_ACCOUNT_LOOKUP_FAILED"),
        db.queryForList("SELECT action FROM audit_events WHERE action LIKE 'BANK_ACCOUNT_LOOKUP%' ORDER BY created_at", String.class));
    assertEquals(
        List.of("058:6789", "058:2222"),
        db.queryForList("SELECT target FROM audit_events WHERE action LIKE 'BANK_ACCOUNT_LOOKUP%' ORDER BY created_at", String.class));
  }

  @Test
  void apiValidatesJwtAudienceOwnershipAndAdminRoles() throws Exception {
    assertEquals(401, request("GET", "/wallets", null, null).statusCode());
    var unregistered = request("GET", "/customers", null, token("alice", "CUSTOMER", "payflow-wallet-api"));
    assertEquals(404, unregistered.statusCode());
    assertTrue(unregistered.body().contains("CUSTOMER_NOT_REGISTERED"));
    assertEquals(
        200,
        request(
                "POST",
                "/customers",
                "{\"displayName\":\"Alice\",\"email\":\"alice@example.test\"}",
                token("alice", "CUSTOMER", "payflow-wallet-api"))
            .statusCode());
    for (String path : List.of("/transfers", "/merchant-payments", "/fundings", "/withdrawals", "/withdrawal-recipients")) {
      assertEquals(400, requestWithKey("POST", path, "{}",
          token("alice", "CUSTOMER", "payflow-wallet-api"), "fixture-key-001").statusCode(), path);
    }
    assertEquals(
        200, request("GET", "/customers", null, token("alice", "CUSTOMER", "payflow-wallet-api"))
            .statusCode());
    assertEquals(
        200, request("GET", "/wallets", null, token("alice", "CUSTOMER", "payflow-wallet-api"))
            .statusCode());
    assertEquals(
        200,
        request("GET", "/transactions", null, token("alice", "CUSTOMER", "payflow-wallet-api"))
            .statusCode());
    assertEquals(
        403,
        request(
                "GET",
                "/admin/reconciliation",
                null,
                token("alice", "CUSTOMER", "payflow-wallet-api"))
            .statusCode());
    assertEquals(
        401,
        request("GET", "/wallets", null, token("alice", "CUSTOMER", "wrong-audience"))
            .statusCode());
    assertEquals(
        400,
        request(
                "POST",
                "/customers",
                "{\"displayName\":\"\",\"email\":\"bad\"}",
                token("alice", "CUSTOMER", "payflow-wallet-api"))
            .statusCode());
    assertEquals(
        200,
        request("GET", "/admin/reconciliation", null, token("admin", "ADMIN", "payflow-wallet-api"))
            .statusCode());
  }

  @Test
  void distributedTokenBucketIsAtomicAcrossConcurrentCallers() throws Exception {
    try (var pool = Executors.newFixedThreadPool(12)) {
      var tasks = new ArrayList<Future<Boolean>>();
      for (int i = 0; i < 50; i++)
        tasks.add(
            pool.submit(
                () -> {
                  var result =
                      cache.execute(
                          com.innocodes.payflow.traffic.TrafficConfiguration.BUCKET,
                          List.of("test:distributed:bucket"),
                          "10",
                          "3600");
                  return ((Number) result.getFirst()).longValue() == 1;
                }));
      int accepted = 0;
      for (var f : tasks) if (f.get(10, TimeUnit.SECONDS)) accepted++;
      assertEquals(10, accepted);
    }
  }

  @Test
  void unavailableRedisNeverAllowsCriticalRiskChecks() {
    var clientConfig =
        org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration.builder()
            .commandTimeout(Duration.ofMillis(100))
            .build();
    var factory =
        new org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory(
            new org.springframework.data.redis.connection.RedisStandaloneConfiguration(
                "127.0.0.1", 1),
            clientConfig);
    factory.afterPropertiesSet();
    factory.start();
    try {
      var unavailable = new StringRedisTemplate(factory);
      var ruleEngine =
          new Guardian(
              db,
              unavailable,
              auditTx,
              new io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
              auditDb);
      var a = user("alice");
      register(a);
      var d = ruleEngine.assess(customers.id(a, true), "redis-down-test", 100);
      assertEquals("REVIEW", d.decision());
      assertTrue(d.reasons().contains("VELOCITY_UNAVAILABLE"));
      assertEquals(1, db.queryForObject("SELECT count(*) FROM risk_decisions", Integer.class));
    } finally {
      factory.destroy();
    }
  }

  @Test
  void lostRedisStateRequiresReviewUntilRecoveryWindowCompletes() {
    cache.delete(List.of("payflow:v1:critical:ready", "payflow:v1:critical:since"));
    var engine = new Guardian(db, cache, auditTx,
        new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), auditDb, true, 3600);
    var a = user("alice");
    register(a);
    var decision = engine.assess(customers.id(a, true), "redis-recovering", 100);
    assertEquals("REVIEW", decision.decision());
    assertTrue(decision.reasons().contains("REDIS_RECOVERING"));
    cache.opsForValue().set("payflow:v1:critical:since", String.valueOf(Instant.now().getEpochSecond() - 3601));
    var recovered = engine.assess(customers.id(a, true), "redis-recovered", 100);
    assertEquals("ALLOW", recovered.decision());
  }

  @Test
  void k6ReadOnlyFixtureSmokeReportsMeasuredResults() throws Exception {
    String executable = "/opt/homebrew/bin/k6";
    org.junit.jupiter.api.Assumptions.assumeTrue(
        java.nio.file.Files.isExecutable(java.nio.file.Path.of(executable)),
        "k6 not installed; no performance claim");
    var a = user("alice");
    UUID wallet = register(a);
    var secret = java.nio.file.Files.createTempFile("payflow-fixture-token-", ".txt");
    try {
      java.nio.file.Files.setPosixFilePermissions(
          secret, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
      java.nio.file.Files.writeString(secret, token("alice", "CUSTOMER", "payflow-wallet-api"));
      var command =
          new ProcessBuilder(
              executable,
              "run",
              "--quiet",
              "--summary-export",
              java.nio.file.Path.of("target/k6-read-summary.json").toAbsolutePath().toString(),
              java.nio.file.Path.of("../../tests/performance/payflow-load.js")
                  .toAbsolutePath()
                  .toString());
      command
          .environment()
          .put("PAYFLOW_BASE_URL", "http://127.0.0.1:" + web.getWebServer().getPort());
      command.environment().put("PAYFLOW_MODE", "read");
      command.environment().put("PAYFLOW_DURATION", "5s");
      command.environment().put("PAYFLOW_TOKEN_FILE", secret.toString());
      command.environment().put("PAYFLOW_WALLET_ID", wallet.toString());
      command.redirectErrorStream(true);
      command.redirectOutput(java.nio.file.Path.of("target/k6-read-output.txt").toFile());
      var process = command.start();
      assertTrue(process.waitFor(30, TimeUnit.SECONDS));
      assertEquals(0, process.exitValue());
      assertEquals(0, db.queryForObject("SELECT count(*) FROM wallet_transactions", Integer.class));
    } finally {
      java.nio.file.Files.deleteIfExists(secret);
    }
  }

  @Test
  void interruptedFinancialTransactionRollsBackBalancesAndJournal() {
    var a = user("alice");
    UUID wallet = register(a);
    UUID id = fund(a, wallet, 1000);
    long journals = db.queryForObject("SELECT count(*) FROM journals", Long.class);
    assertThrows(
        IllegalStateException.class,
        () ->
            new TransactionTemplate(tx)
                .executeWithoutResult(
                    s -> {
                      accounting.post(
                          id,
                          "CRASH_TEST",
                          accounting.account(wallet, "AVAILABLE"),
                          WalletAccounting.CLEARING,
                          100);
                      throw new IllegalStateException("simulated interruption");
                    }));
    assertEquals(1000, available(wallet));
    assertEquals(journals, db.queryForObject("SELECT count(*) FROM journals", Long.class));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void durableBlockedDecisionSurvivesFinancialRollback() {
    var a = user("alice");
    UUID wallet = register(a);
    assertThrows(
        DomainFailure.class,
        () -> operations.withdraw(a, "blocked-key-1", "blocked-ref-1", wallet, 10000001));
    assertEquals(0, db.queryForObject("SELECT count(*) FROM wallet_transactions", Integer.class));
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM risk_decisions WHERE decision='BLOCK'", Integer.class));
    String payload =
        db.queryForObject(
            "SELECT payload FROM wallet_outbox WHERE event_type='RiskDecision'", String.class);
    var event = tools.jackson.databind.json.JsonMapper.builder().build().readTree(payload);
    assertEquals("RiskDecision", event.path("type").asText());
    assertEquals(
        db.queryForObject("SELECT id FROM risk_decisions", UUID.class).toString(),
        event.path("decisionId").asText());
    assertTrue(event.has("occurredAt"));
    assertTrue(event.has("correlationId"));
  }

  @Test
  void scopedVersionedRulesAndReviewedTransfersAreAuditable() {
    Jwt a = user("alice"), b = user("bob");
    UUID source = register(a), destination = register(b);
    fund(a, source, 1000);
    int version = guardian.newRule("admin", customers.id(a, true), 1000, 100, 100, 120);
    var tx =
        operations.transfer(a, "review-key-1", "review-ref-1", source, destination, 200, false);
    assertEquals("REVIEW", tx.get("status"));
    assertEquals(1000, available(source));
    operations.review(user("admin"), (UUID) tx.get("id"), true);
    assertEquals(800, available(source));
    assertEquals(200, available(destination));
    assertTrue(accounting.reconcile().isEmpty());
    assertEquals(
        version,
        db.queryForObject(
            "SELECT rule_version FROM risk_decisions WHERE customer_id=? AND"
                + " reference='review-ref-1'",
            Integer.class,
            customers.id(a, true)));
  }

  @Test
  void recipientChangeConflictsAndAccountClosureRequiresZeroBalance() {
    var a = user("alice");
    UUID wallet = register(a);
    fund(a, wallet, 1000);
    assertThrows(DomainFailure.class, () -> customers.closeWallet(a, wallet));
    operations.withdraw(a, "recipient-key-1", "recipient-ref-1", wallet, 100, "RCP_TEST_ONE");
    assertThrows(
        DomainFailure.class,
        () ->
            operations.withdraw(
                a, "recipient-key-1", "recipient-ref-1", wallet, 100, "RCP_TEST_TWO"));
    var b = user("bob");
    UUID empty = register(b);
    customers.closeWallet(b, empty);
    assertThrows(
        DomainFailure.class,
        () -> operations.withdraw(b, "closed-key-1", "closed-ref-1", empty, 1));
  }

  @Test
  void committedJournalCannotAcquireAdditionalBalancedLegs() {
    var actor = user("alice");
    UUID wallet = register(actor);
    UUID id = fund(actor, wallet, 1000);
    UUID journal =
        db.queryForObject("SELECT id FROM journals WHERE transaction_id=?", UUID.class, id);
    assertThrows(
        Exception.class,
        () ->
            new TransactionTemplate(tx)
                .executeWithoutResult(
                    ignored -> {
                      db.update(
                          "INSERT INTO postings(id,journal_id,account_id,side,amount)"
                              + " VALUES(?,?,?,'DEBIT',100)",
                          UUID.randomUUID(),
                          journal,
                          WalletAccounting.CLEARING);
                      db.update(
                          "INSERT INTO postings(id,journal_id,account_id,side,amount)"
                              + " VALUES(?,?,?,'CREDIT',100)",
                          UUID.randomUUID(),
                          journal,
                          accounting.account(wallet, "AVAILABLE"));
                    }));
    assertEquals(
        2,
        db.queryForObject(
            "SELECT count(*) FROM postings WHERE journal_id=?", Integer.class, journal));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void fundingSnapshotSurvivesProfileChangeAndPendingIntentPreventsClosure() {
    var actor = user("alice");
    UUID wallet = register(actor);
    var intent = funding.initialize(actor, "pending-fund-key", "pending-fund-ref", wallet, 500);
    assertThrows(DomainFailure.class, () -> customers.closeWallet(actor, wallet));
    customers.update(actor, "Alice", "updated@example.test");
    fake.settle((String) intent.get("provider_reference"), true);
    funding.verify(actor, (UUID) intent.get("id"));
    assertEquals(500, available(wallet));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void authenticatedTransferApiReturnsSafeReceiptAndEnforcesSourceOwner() throws Exception {
    Jwt a = user("alice"), b = user("bob");
    UUID source = register(a), destination = register(b);
    fund(a, source, 1000);
    String body =
        "{\"sourceWallet\":\""
            + source
            + "\",\"destinationWallet\":\""
            + destination
            + "\",\"amount\":\"1.25\",\"currency\":\"NGN\",\"reference\":\"api-transfer-ref\"}";
    String bearer = token("alice", "CUSTOMER", "payflow-wallet-api");
    assertEquals(400, request("POST", "/transfers", body, bearer).statusCode());
    assertEquals(
        404,
        requestWithKey(
                "POST",
                "/transfers",
                body,
                token("bob", "CUSTOMER", "payflow-wallet-api"),
                "api-transfer-key")
            .statusCode());
    var result = requestWithKey("POST", "/transfers", body, bearer, "api-transfer-key");
    assertEquals(200, result.statusCode());
    var json = tools.jackson.databind.json.JsonMapper.builder().build();
    var receipt = json.readTree(result.body());
    assertEquals("SUCCESSFUL", receipt.path("status").asText());
    assertEquals(125, receipt.path("amount_minor").asLong());
    assertFalse(receipt.has("request_hash"));
    assertFalse(receipt.has("idempotency_key"));
    assertEquals(
        200, requestWithKey("POST", "/transfers", body, bearer, "api-transfer-key").statusCode());
    assertEquals(875, available(source));
    assertEquals(125, available(destination));
    var history = request("GET", "/transactions?reference=api-transfer-ref", null, bearer);
    assertEquals(1, json.readTree(history.body()).size());
    assertEquals(403, request("GET", "/metrics", null, bearer).statusCode());
  }

  @Test
  void migrationIndexesAndActualQueryPlansAreInspectable() throws Exception {
    var a = user("alice");
    UUID wallet = register(a);
    UUID id = fund(a, wallet, 1000);
    for (String index :
        List.of(
            "postings_journal",
            "risk_retry_history",
            "wallet_outbox_aggregate_pending",
            "transaction_history",
            "funding_reconcile_due"))
      assertEquals(
          1,
          db.queryForObject(
              "SELECT count(*) FROM pg_indexes WHERE schemaname='public' AND indexname=?",
              Integer.class,
              index));
    var plans = new ArrayList<String>();
    plans.add(
        "Small disposable fixture; planner may correctly prefer sequential scans. Not a production"
            + " capacity benchmark.");
    plans.addAll(
        db.queryForList(
            "EXPLAIN (ANALYZE,BUFFERS) SELECT * FROM wallet_transactions WHERE customer_id=? ORDER"
                + " BY created_at DESC,id LIMIT 20",
            String.class,
            customers.id(a, true)));
    UUID journal =
        db.queryForObject("SELECT id FROM journals WHERE transaction_id=?", UUID.class, id);
    plans.addAll(
        db.queryForList(
            "EXPLAIN (ANALYZE,BUFFERS) SELECT sum(CASE WHEN side='DEBIT' THEN amount ELSE -amount"
                + " END) FROM postings WHERE journal_id=?",
            String.class,
            journal));
    java.nio.file.Files.write(java.nio.file.Path.of("target/query-plans.txt"), plans);
  }

  @Test
  void unsupportedExternalPayoutDoesNotReserveCustomerMoney() {
    var a = user("alice");
    UUID wallet = register(a);
    fund(a, wallet, 1000);
    var unavailableProvider =
        new HttpPaystack("sk_test_fixture_not_a_real_key", "fixture-integration");
    var controller =
        new PayoutController(operations, payouts, unavailableProvider, customers);
    var failure =
        assertThrows(
            DomainFailure.class,
            () ->
                controller.withdraw(
                    a,
                    "unavailable-payout-key",
                    new PayoutController.Withdrawal(
                        wallet,
                        new java.math.BigDecimal("1.00"),
                        "NGN",
                        "unavailable-payout-ref",
                        "RCP_FIXTURE")));
    assertEquals("PAYOUT_PROVIDER_NOT_CONFIGURED", failure.code);
    assertEquals(1000, available(wallet));
    assertEquals(
        0,
        db.queryForObject(
            "SELECT count(*) FROM wallet_transactions WHERE kind='WITHDRAWAL'", Integer.class));
  }

  @Test
  void metricsMachineScopeCannotBecomeAnAdministrator() throws Exception {
    String machine =
        token(
            "metrics-fixture",
            "ADMIN",
            "payflow-wallet-api",
            "payflow-observability",
            "metrics.read");
    var scrape = request("GET", "/metrics", null, machine);
    assertEquals(200, scrape.statusCode());
    assertTrue(scrape.body().contains("payflow_wallet_outbox_pending"));
    assertEquals(403, request("GET", "/admin/reconciliation", null, machine).statusCode());
    assertEquals(
        403,
        request(
                "GET",
                "/metrics",
                null,
                token(
                    "metrics-fixture",
                    "ADMIN",
                    "payflow-wallet-api",
                    "payflow-observability",
                    "unrelated.scope"))
            .statusCode());
  }

  static class PayoutFixture implements PaystackProvider {
    final java.util.concurrent.atomic.AtomicInteger posts =
        new java.util.concurrent.atomic.AtomicInteger();
    volatile String status = "pending", ref, recipient = "RCP_FIXTURE";
    volatile long amount;
    volatile boolean timeout, mismatch;

    public Initialized initialize(String r, long a, String e) {
      throw new UnsupportedOperationException();
    }

    public Result verify(String r) {
      throw new UnsupportedOperationException();
    }

    public boolean payoutsEnabled() {
      return true;
    }

    public Recipient createRecipient(String account, String bank) {
      return new Recipient(recipient, "Fixture account", bank, account.substring(6));
    }

    public Transfer initiateTransfer(String r, long a, String rc) {
      posts.incrementAndGet();
      ref = r;
      amount = a;
      recipient = rc;
      if (timeout)
        throw new DomainFailure(
            org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "PROVIDER_UNAVAILABLE");
      return new Transfer(r, a, "NGN", rc, "success", "TRF_FIXTURE", "fixture", true);
    }

    public Transfer verifyTransfer(String r) {
      return new Transfer(
          r,
          mismatch ? amount + 1 : amount,
          "NGN",
          recipient,
          status,
          "TRF_FIXTURE",
          "fixture",
          true);
    }
  }

  PayoutWorkflow payoutWorkflow(PayoutFixture provider) {
    return new PayoutWorkflow(db, customers, operations, accounting, provider, tx, "fixture");
  }

  @Test
  void payoutAcknowledgementNeverSettlesAndDuplicateRequestsDispatchOnce() {
    var a = user("alice");
    UUID wallet = register(a);
    fund(a, wallet, 1000);
    var provider = new PayoutFixture();
    var flow = payoutWorkflow(provider);
    flow.recipient(a, "fixture-recipient-key", "0000000000", "058");
    var result =
        flow.initiate(a, "fixture-payout-key", "fixture-payout-ref", wallet, 300, "RCP_FIXTURE");
    UUID id = (UUID) result.get("id");
    assertEquals("PENDING", result.get("status"));
    assertEquals(700, available(wallet));
    flow.initiate(a, "fixture-payout-key", "fixture-payout-ref", wallet, 300, "RCP_FIXTURE");
    assertEquals(1, provider.posts.get());
    provider.status = "success";
    flow.verify(a, id);
    flow.verify(a, id);
    flow.webhook(
        ("{\"event\":\"transfer.failed\",\"data\":{\"reference\":\"" + provider.ref + "\"}}")
            .getBytes());
    assertEquals("SUCCESSFUL", operations.row(id).get("status"));
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM journals WHERE transaction_id=? AND phase='PAYOUT'",
            Integer.class,
            id));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void timedOutTransferRemainsReservedAndNeverBlindlyRetriesPost() {
    var a = user("alice");
    UUID wallet = register(a);
    fund(a, wallet, 1000);
    var provider = new PayoutFixture();
    provider.timeout = true;
    var flow = payoutWorkflow(provider);
    flow.recipient(a, "fixture-recipient-key", "0000000000", "058");
    assertThrows(
        DomainFailure.class,
        () ->
            flow.initiate(
                a, "fixture-payout-key", "fixture-payout-ref", wallet, 300, "RCP_FIXTURE"));
    var result =
        flow.initiate(a, "fixture-payout-key", "fixture-payout-ref", wallet, 300, "RCP_FIXTURE");
    assertEquals(1, provider.posts.get());
    assertEquals(700, available(wallet));
    UUID id = (UUID) result.get("id");
    flow.verify(a, id);
    assertEquals("PENDING", operations.row(id).get("status"));
    provider.status = "success";
    flow.reconcile();
    assertEquals("SUCCESSFUL", operations.row(id).get("status"));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void verifiedFailureReleasesOnceAndContradictorySuccessIsQuarantined() {
    var a = user("alice");
    UUID wallet = register(a);
    fund(a, wallet, 1000);
    var provider = new PayoutFixture();
    var flow = payoutWorkflow(provider);
    flow.recipient(a, "fixture-recipient-key", "0000000000", "058");
    UUID id =
        (UUID)
            flow.initiate(a, "fixture-payout-key", "fixture-payout-ref", wallet, 300, "RCP_FIXTURE")
                .get("id");
    provider.mismatch = true;
    assertThrows(DomainFailure.class, () -> flow.verify(a, id));
    assertEquals(700, available(wallet));
    provider.mismatch = false;
    provider.status = "failed";
    flow.verify(a, id);
    flow.verify(a, id);
    assertEquals(1000, available(wallet));
    provider.status = "success";
    flow.verify(a, id);
    assertEquals(
        "REVIEW",
        db.queryForObject(
            "SELECT status FROM payout_attempts WHERE transaction_id=?", String.class, id));
    assertEquals(1000, available(wallet));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void verifiedReversalAfterSuccessfulPayoutRestoresFundsExactlyOnce() {
    var a = user("alice");
    UUID wallet = register(a);
    fund(a, wallet, 1000);
    var provider = new PayoutFixture();
    var flow = payoutWorkflow(provider);
    flow.recipient(a, "fixture-recipient-key", "0000000000", "058");
    UUID id =
        (UUID)
            flow.initiate(a, "fixture-payout-key", "fixture-payout-ref", wallet, 300, "RCP_FIXTURE")
                .get("id");
    provider.status = "success";
    flow.verify(a, id);
    provider.status = "reversed";
    flow.verify(a, id);
    flow.verify(a, id);
    assertEquals(1000, available(wallet));
    assertEquals("REVERSED", operations.row(id).get("status"));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void lateReversalToClosedWalletCanBeReviewedAndReopenedWithoutLosingFunds() {
    var a = user("alice");
    UUID wallet = register(a);
    fund(a, wallet, 1000);
    var provider = new PayoutFixture();
    var flow = payoutWorkflow(provider);
    flow.recipient(a, "fixture-recipient-key", "0000000000", "058");
    UUID id =
        (UUID)
            flow.initiate(
                    a, "fixture-payout-key", "fixture-payout-ref", wallet, 1000, "RCP_FIXTURE")
                .get("id");
    provider.status = "success";
    flow.verify(a, id);
    customers.closeWallet(a, wallet);
    provider.status = "reversed";
    flow.verify(a, id);
    assertEquals(1000, available(wallet));
    assertThrows(
        DomainFailure.class,
        () -> operations.withdraw(a, "closed-withdraw-key", "closed-withdraw-ref", wallet, 100));
    customers.reopenWallet(user("admin"), wallet);
    customers.reopenWallet(user("admin"), wallet);
    operations.withdraw(a, "reopen-withdraw-key", "reopen-withdraw-ref", wallet, 100);
    assertEquals(900, available(wallet));
    assertTrue(accounting.reconcile().isEmpty());
    assertEquals(
        1,
        db.queryForObject(
            "SELECT count(*) FROM audit_events WHERE action='WALLET_REOPENED'", Integer.class));
  }

  @Test
  void payoutRecipientCannotBeUsedByAnotherCustomerAndCreationIsIdempotent() {
    Jwt a = user("alice"), b = user("bob");
    UUID source = register(a), other = register(b);
    fund(b, other, 1000);
    var provider = new PayoutFixture();
    var flow = payoutWorkflow(provider);
    var recipient = flow.recipient(a, "fixture-recipient-key", "0000000000", "058");
    assertThrows(
        DomainFailure.class,
        () -> flow.recipient(a, "different-recipient-key", "0000000000", "058"));
    assertEquals(
        recipient.get("id"),
        flow.recipient(a, "fixture-recipient-key", "0000000000", "058").get("id"));
    assertThrows(
        DomainFailure.class, () -> flow.recipient(a, "fixture-recipient-key", "1111111111", "058"));
    assertThrows(
        DomainFailure.class,
        () ->
            flow.initiate(
                b, "fixture-payout-key", "fixture-payout-ref", other, 300, "RCP_FIXTURE"));
    assertEquals(0, provider.posts.get());
  }

  @Test
  void authoritativeLateFundingSuccessAfterFailedResultCreditsOnce() {
    var a = user("alice");
    UUID wallet = register(a);
    var intent = funding.initialize(a, "late-funding-key", "late-funding-ref", wallet, 500);
    UUID id = (UUID) intent.get("id");
    String ref = (String) intent.get("provider_reference");
    fake.settle(ref, false);
    funding.verify(a, id);
    assertEquals("FAILED", operations.row(id).get("status"));
    fake.settle(ref, true);
    funding.verify(a, id);
    funding.verify(a, id);
    assertEquals(500, available(wallet));
    assertEquals("SUCCESSFUL", operations.row(id).get("status"));
    assertTrue(accounting.reconcile().isEmpty());
  }

  @Test
  void simulatorVerificationSurvivesProviderInstanceRestart() {
    var a = user("alice");
    UUID wallet = register(a);
    var intent = funding.initialize(a, "restart-funding-key", "restart-funding-ref", wallet, 500);
    String ref = (String) intent.get("provider_reference");
    var restarted = new FakePaystack(db);
    assertEquals("pending", restarted.verify(ref).status());
    restarted.settle(ref, true);
    funding.verify(a, (UUID) intent.get("id"));
    assertEquals(500, available(wallet));
    assertTrue(accounting.reconcile().isEmpty());
  }

  String token(String subject, String role, String audience) throws Exception {
    return token(subject, role, audience, "payflow-wallet-portal", "");
  }

  String token(String subject, String role, String audience, String client, String scope)
      throws Exception {
    var claims =
        new JWTClaimsSet.Builder()
            .issuer(ISSUER)
            .subject(subject)
            .audience(audience)
            .issueTime(new Date())
            .expirationTime(Date.from(Instant.now().plusSeconds(300)))
            .claim("typ", "Bearer")
            .claim("azp", client)
            .claim("scope", scope)
            .claim("realm_access", Map.of("roles", List.of(role)))
            .build();
    var jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
    jwt.sign(new RSASSASigner(KEY));
    return jwt.serialize();
  }

  HttpResponse<String> request(String method, String path, String body, String token)
      throws Exception {
    return requestWithKey(method, path, body, token, null);
  }

  HttpResponse<String> requestWithKey(
      String method, String path, String body, String token, String key) throws Exception {
    var b =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:" + web.getWebServer().getPort() + "/api/v1"
                        + (path.startsWith("/admin/") || path.startsWith("/provider/")
                                || path.startsWith("/support/") || path.equals("/metrics")
                                ? "/platform" : "") + path))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(8));
    if (token != null) b.header("Authorization", "Bearer " + token);
    if (key != null) b.header("Idempotency-Key", key);
    return HttpClient.newHttpClient()
        .send(
            b.method(
                    method,
                    body == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }
}
