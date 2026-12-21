package com.innocodes.payflow.wallet.paystack.infrastructure;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.paystack.PaystackProvider;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "payflow.provider.mode", havingValue = "paystack-test")
public class HttpPaystack implements PaystackProvider {
  final HttpClient http;
  final JsonMapper json = JsonMapper.builder().build();
  final String key, integration, base, callbackUrl;
  final boolean transfersEnabled;
  final java.util.concurrent.Semaphore permits = new java.util.concurrent.Semaphore(8);
  final AtomicInteger failures = new AtomicInteger();
  volatile long reopenAt;

  public HttpPaystack(String key, String integration) {
    this(key, integration, false, "");
  }

  @org.springframework.beans.factory.annotation.Autowired
  public HttpPaystack(
      @Value("${payflow.provider.secret-key}") String key,
      @Value("${payflow.provider.integration-id}") String integration,
      @Value("${payflow.provider.transfers-enabled:false}") boolean enabled,
      @Value("${payflow.provider.callback-url:}") String callbackUrl) {
    this(
        key,
        integration,
        "https://api.paystack.co",
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build(),
        enabled,
        callbackUrl);
  }

  HttpPaystack(String key, String integration, String base, HttpClient client, boolean enabled, String callbackUrl) {
    if (!key.startsWith("sk_test_") || integration.isBlank())
      throw new IllegalArgumentException("Only configured Paystack test credentials are permitted");
    this.transfersEnabled = enabled;
    this.key = key;
    this.integration = integration;
    this.base = base;
    this.callbackUrl = requireSafeCallback(callbackUrl);
    http = client;
  }

  /** Blank disables the callback; otherwise HTTPS, or plain HTTP only on loopback for local development. */
  static String requireSafeCallback(String callbackUrl) {
    if (callbackUrl.isBlank()) return callbackUrl;
    URI callback = URI.create(callbackUrl);
    boolean loopbackHttp = "http".equals(callback.getScheme())
        && Set.of("localhost", "127.0.0.1", "::1", "[::1]").contains(callback.getHost());
    if (callback.getHost() == null || callback.getUserInfo() != null || callback.getFragment() != null
        || !("https".equals(callback.getScheme()) || loopbackHttp))
      throw new IllegalArgumentException("Invalid Paystack callback URL");
    return callbackUrl;
  }

  public Initialized initialize(String ref, long minor, String email) {
    Map<String, Object> payload = new HashMap<>();
    payload.put("reference", ref);
    payload.put("amount", minor);
    payload.put("currency", "NGN");
    payload.put("email", email);
    payload.put("metadata", json.writeValueAsString(Map.of("payflowIntegration", integration, "payflowReference", ref)));
    if (!callbackUrl.isBlank()) payload.put("callback_url", callbackUrl);
    JsonNode d =
        request(
            "/transaction/initialize",
            json.writeValueAsString(payload));
    if (!ref.equals(d.path("reference").asText())) throw unavailable();
    String url = d.path("authorization_url").asText();
    URI checkout = URI.create(url);
    if (!"https".equals(checkout.getScheme())
        || !"checkout.paystack.com".equals(checkout.getHost())) throw unavailable();
    return new Initialized(ref, url, false);
  }

  public Result verify(String ref) {
    if (!ref.matches("PF-[a-f0-9-]{36}"))
      throw DomainFailure.conflict("INVALID_PROVIDER_REFERENCE");
    JsonNode d = request("/transaction/verify/" + ref, null);
    if (!"test".equals(d.path("domain").asText())
        || !ref.equals(d.path("reference").asText())
        || !d.path("amount").isIntegralNumber())
      throw DomainFailure.conflict("PROVIDER_RESULT_MISMATCH");
    JsonNode metadata = d.path("metadata");
    if (metadata.isString()) {
      try {
        metadata = json.readTree(metadata.asText());
      } catch (Exception invalid) {
        throw DomainFailure.conflict("PROVIDER_RESULT_MISMATCH");
      }
    }
    if (!integration.equals(metadata.path("payflowIntegration").asText())
        || !ref.equals(metadata.path("payflowReference").asText()))
      throw DomainFailure.conflict("PROVIDER_RESULT_MISMATCH");
    return new Result(
        ref,
        d.path("amount").asLong(),
        d.path("currency").asText(),
        d.path("status").asText(),
        metadata.path("payflowIntegration").asText(),
        d.path("customer").path("email").asText(),
        d.path("id").asText(),
        false);
  }

  @Override
  public boolean payoutsEnabled() {
    return transfersEnabled;
  }

  /** Bank name enquiry. Needs only the secret key, not Transfers, so lookup works before payouts. */
  @Override
  public BankAccount resolveAccount(String account, String bank) {
    if (!account.matches("[0-9]{10}") || !bank.matches("[0-9]{3,6}"))
      throw DomainFailure.conflict("INVALID_BANK_ACCOUNT");
    JsonNode resolved =
        request("/bank/resolve?account_number=" + account + "&bank_code=" + bank, null);
    if (!account.equals(resolved.path("account_number").asText())
        || resolved.path("account_name").asText().isBlank())
      throw DomainFailure.conflict("BANK_RESOLUTION_MISMATCH");
    return new BankAccount(account, bank, resolved.path("account_name").asText(), false);
  }

  @Override
  public Recipient createRecipient(String account, String bank) {
    requireTransfers();
    String accountName = resolveAccount(account, bank).accountName();
    JsonNode d =
        request(
            "/transferrecipient",
            json.writeValueAsString(
                Map.of(
                    "type",
                    "nuban",
                    "name",
                    accountName,
                    "account_number",
                    account,
                    "bank_code",
                    bank,
                    "currency",
                    "NGN")));
    if (!"test".equals(d.path("domain").asText())
        || !integration.equals(d.path("integration").asText())
        || !"NGN".equals(d.path("currency").asText())
        || !d.path("active").asBoolean()
        || !account.equals(d.path("details").path("account_number").asText())
        || !bank.equals(d.path("details").path("bank_code").asText())
        || !d.path("recipient_code").asText().matches("RCP_[A-Za-z0-9]+"))
      throw DomainFailure.conflict("RECIPIENT_RESULT_MISMATCH");
    return new Recipient(
        d.path("recipient_code").asText(),
        accountName,
        bank,
        account.substring(6));
  }

  @Override
  public Transfer initiateTransfer(String reference, long amount, String recipient) {
    requireTransfers();
    checkTransferReference(reference);
    JsonNode d =
        request(
            "/transfer",
            json.writeValueAsString(
                Map.of(
                    "source",
                    "balance",
                    "reference",
                    reference,
                    "amount",
                    amount,
                    "recipient",
                    recipient,
                    "currency",
                    "NGN",
                    "reason",
                    "PayFlow wallet withdrawal")));
    // An acknowledgement is never settlement evidence. Verification is a separate GET.
    return new Transfer(
        reference,
        amount,
        "NGN",
        recipient,
        "pending",
        d.path("transfer_code").asText(),
        integration,
        false);
  }

  @Override
  public Transfer verifyTransfer(String reference) {
    requireTransfers();
    checkTransferReference(reference);
    JsonNode d = request("/transfer/verify/" + reference, null);
    if (!d.path("amount").isIntegralNumber())
      throw DomainFailure.conflict("PAYOUT_RESULT_MISMATCH");
    JsonNode recipient = d.path("recipient");
    return new Transfer(
        d.path("reference").asText(),
        d.path("amount").asLong(),
        d.path("currency").asText(),
        recipient.isString() ? recipient.asText() : recipient.path("recipient_code").asText(),
        d.path("status").asText(),
        d.path("transfer_code").asText(),
        d.path("integration").asText(),
        "test".equals(d.path("domain").asText()));
  }

  private void requireTransfers() {
    if (!transfersEnabled)
      throw new DomainFailure(HttpStatus.SERVICE_UNAVAILABLE, "PAYOUT_PROVIDER_NOT_CONFIGURED");
  }

  private void checkTransferReference(String ref) {
    if (!ref.matches("pw-[a-f0-9-]{36}")) throw DomainFailure.conflict("INVALID_PAYOUT_REFERENCE");
  }

  JsonNode request(String path, String body) {
    if (!permits.tryAcquire()) throw unavailable();
    try {
      return execute(path, body);
    } finally {
      permits.release();
    }
  }

  JsonNode execute(String path, String body) {
    if (reopenAt > System.currentTimeMillis()) throw unavailable();
    boolean lookup = path.startsWith("/bank/resolve");
    // A name enquiry gets one attempt: retries would spend the provider's lookup quota and
    // outlast the gateway's read timeout. Other reads retry; writes never do.
    int attempts = body == null && !lookup ? 3 : 1;
    for (int n = 0; n < attempts; n++) {
      try {
        var b =
            HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(4))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json");
        var response =
            http.send(
                body == null
                    ? b.GET().build()
                    : b.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        // An unknown account is an answer, not an outage: no retry and no circuit-breaker strike.
        if (lookup && (response.statusCode() == 400 || response.statusCode() == 422))
          throw DomainFailure.denied();
        // Paystack test mode allows 3 real bank lookups a day; that limit is not an outage.
        if (lookup && response.statusCode() == 429)
          throw new DomainFailure(HttpStatus.TOO_MANY_REQUESTS, "LOOKUP_LIMIT_REACHED");
        if (response.statusCode() < 200 || response.statusCode() >= 300)
          throw new IllegalStateException("Provider unavailable");
        var parsed = json.readTree(response.body());
        if (!parsed.path("status").asBoolean())
          throw new IllegalStateException("Provider unavailable");
        failures.set(0);
        return parsed.path("data");
      } catch (DomainFailure e) {
        failures.set(0);
        throw e;
      } catch (Exception e) {
        if (e instanceof InterruptedException) {
          Thread.currentThread().interrupt();
          throw unavailable();
        }
        if (failures.incrementAndGet() >= 3) reopenAt = System.currentTimeMillis() + 30000;
        if (n + 1 < attempts)
          try {
            Thread.sleep(
                100L * (1L << n) + java.util.concurrent.ThreadLocalRandom.current().nextLong(50));
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
          }
      }
    }
    throw unavailable();
  }

  DomainFailure unavailable() {
    return new DomainFailure(HttpStatus.SERVICE_UNAVAILABLE, "PROVIDER_UNAVAILABLE");
  }
}
