package com.innocodes.payflow.wallet;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform")
public class WalletController {
  final io.micrometer.prometheusmetrics.PrometheusMeterRegistry prometheus;
  final Guardian guardian;

  final CustomerService customers;
  final WalletOperations operations;
  final FundingWorkflow funding;
  final WebhookVerifier webhook;
  final PaystackProvider provider;
  final WalletAccounting accounting;
  final JdbcTemplate db;
  final PayoutWorkflow payouts;

  public WalletController(
      CustomerService customers,
      WalletOperations operations,
      FundingWorkflow funding,
      WebhookVerifier webhook,
      PaystackProvider provider,
      WalletAccounting accounting,
      JdbcTemplate db,
      Guardian guardian,
      io.micrometer.prometheusmetrics.PrometheusMeterRegistry prometheus,
      PayoutWorkflow payouts) {
    this.customers = customers;
    this.operations = operations;
    this.funding = funding;
    this.webhook = webhook;
    this.provider = provider;
    this.accounting = accounting;
    this.db = db;
    this.guardian = guardian;
    this.prometheus = prometheus;
    this.payouts = payouts;
  }

  public record Profile(
      @NotBlank @Size(max = 100) String displayName,
      @NotBlank @Email @Size(max = 254) String email) {}

  public record Movement(
      @NotNull UUID sourceWallet,
      @NotNull UUID destinationWallet,
      @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
      @Pattern(regexp = "NGN") @NotNull String currency,
      @Pattern(regexp = "[A-Za-z0-9_-]{8,100}") @NotNull String reference) {}

  public record Fund(
      @NotNull UUID walletId,
      @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
      @NotNull @Pattern(regexp = "NGN") String currency,
      @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{8,100}") String reference) {}

  public record Withdrawal(
      @NotNull UUID walletId,
      @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
      @NotNull @Pattern(regexp = "NGN") String currency,
      @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{8,100}") String reference,
      @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{4,100}") String recipientCode) {}

  public record Review(boolean approve) {}

  public record Rules(
      @Positive long maxAmountMinor,
      @Positive long reviewAmountMinor,
      @Min(1) @Max(1000) int maxPerMinute,
      @Min(1) @Max(3600) int windowSeconds) {}

  @PostMapping("/customers/me")
  Object register(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Profile body) {
    return customers.register(jwt, body.displayName(), body.email());
  }

  @GetMapping("/customers/me")
  Object profile(@AuthenticationPrincipal Jwt jwt) {
    return customers.profile(jwt);
  }

  @PutMapping("/customers/me")
  Object update(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Profile body) {
    return customers.update(jwt, body.displayName(), body.email());
  }

  @GetMapping("/wallets")
  Object wallets(@AuthenticationPrincipal Jwt jwt) {
    return customers.wallets(jwt);
  }

  @GetMapping("/wallets/{id}")
  Object wallet(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    return customers.wallet(jwt, id);
  }

  @PostMapping("/wallets/{id}/close")
  void close(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    customers.closeWallet(jwt, id);
  }

  @PostMapping("/transfers")
  Object transfer(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @Valid @RequestBody Movement body) {
    return TransactionResponse.from(
        operations.transfer(
            jwt,
            key,
            body.reference(),
            body.sourceWallet(),
            body.destinationWallet(),
            Money.minor(body.amount()),
            false));
  }

  @PostMapping("/merchant-payments")
  Object merchantPayment(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @Valid @RequestBody Movement body) {
    return TransactionResponse.from(
        operations.transfer(
            jwt,
            key,
            body.reference(),
            body.sourceWallet(),
            body.destinationWallet(),
            Money.minor(body.amount()),
            true));
  }

  @PostMapping("/merchant/register")
  Object merchant(@AuthenticationPrincipal Jwt jwt) {
    return operations.merchant(jwt);
  }

  @PostMapping("/funding")
  Object fund(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @Valid @RequestBody Fund body) {
    return TransactionResponse.from(
        funding.initialize(
            jwt, key, body.reference(), body.walletId(), Money.minor(body.amount())));
  }

  @PostMapping("/funding/{id}/verify")
  Object verify(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    return TransactionResponse.from(funding.verify(jwt, id));
  }

  @PostMapping("/provider/webhook")
  void webhook(
      @RequestBody byte[] body,
      @RequestHeader(value = "Paystack-Signature", required = false) String signature,
      @RequestHeader(value = "x-paystack-signature", required = false) String legacy) {
    if (body.length > 65536) throw DomainFailure.conflict("WEBHOOK_TOO_LARGE");
    webhook.verify(body, signature, legacy);
    funding.webhook(body);
    payouts.webhook(body);
  }

  @GetMapping("/transactions/{id}")
  Object get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    return TransactionResponse.from(operations.get(jwt, id));
  }

  @GetMapping("/transactions")
  Object history(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int size,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String reference) {
    return operations.history(jwt, page, size, status, reference);
  }

  @PostMapping("/withdrawals")
  Object withdraw(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @Valid @RequestBody Withdrawal body) {
    if (!provider.simulated())
      return TransactionResponse.from(
          payouts.initiate(
              jwt,
              key,
              body.reference(),
              body.walletId(),
              Money.minor(body.amount()),
              body.recipientCode()));
    return TransactionResponse.from(
        operations.withdraw(
            jwt,
            key,
            body.reference(),
            body.walletId(),
            Money.minor(body.amount()),
            body.recipientCode()));
  }

  public record RecipientRequest(
      @NotNull @Pattern(regexp = "[0-9]{10}") String accountNumber,
      @NotNull @Pattern(regexp = "[0-9]{3,6}") String bankCode) {}

  @PostMapping("/withdrawal-recipients")
  Object recipient(
      @AuthenticationPrincipal Jwt actor,
      @RequestHeader("Idempotency-Key") String key,
      @Valid @RequestBody RecipientRequest body) {
    return payouts.recipient(actor, key, body.accountNumber(), body.bankCode());
  }

  @GetMapping("/withdrawal-recipients")
  Object recipients(@AuthenticationPrincipal Jwt actor) {
    return payouts.recipients(actor);
  }

  @GetMapping("/withdrawals/{id}")
  Object payoutStatus(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
    return payouts.status(actor, id);
  }

  @PostMapping("/withdrawals/{id}/verify")
  Object verifyPayout(@AuthenticationPrincipal Jwt actor, @PathVariable UUID id) {
    return TransactionResponse.from(payouts.verify(actor, id));
  }

  @GetMapping("/notifications")
  Object notifications(
      @AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page) {
    if (page < 0 || page > 10000) throw DomainFailure.conflict("INVALID_PAGE");
    return db.queryForList(
        "SELECT id,transaction_id,status,created_at FROM customer_notifications WHERE customer_id=?"
            + " ORDER BY created_at DESC,id DESC LIMIT 50 OFFSET ?",
        customers.id(jwt, false),
        (long) page * 50);
  }

  @GetMapping(value = "/metrics", produces = "text/plain; version=0.0.4; charset=utf-8")
  String metrics() {
    return prometheus.scrape();
  }

  @GetMapping("/support/status/{reference}")
  Object support(@AuthenticationPrincipal Jwt jwt, @PathVariable String reference) {
    customers.audit(jwt.getSubject(), "SUPPORT_STATUS_READ", Guardian.hash(reference));
    return db.queryForList(
        "SELECT reference,kind,status,currency,created_at FROM wallet_transactions WHERE"
            + " reference=?",
        reference);
  }

  @PostMapping("/admin/wallets/{id}/reopen")
  void reopen(@AuthenticationPrincipal Jwt admin, @PathVariable UUID id) {
    customers.reopenWallet(admin, id);
  }

  @PostMapping("/admin/customers/{id}/{status}")
  void status(
      @AuthenticationPrincipal Jwt admin, @PathVariable UUID id, @PathVariable String status) {
    customers.status(admin, id, status);
  }

  @GetMapping("/admin/reconciliation")
  Object reconcile() {
    return accounting.reconcile();
  }

  @GetMapping("/admin/risk-decisions")
  Object decisions() {
    return db.queryForList(
        "SELECT id,reference,rule_version,decision,score,reasons,created_at FROM risk_decisions"
            + " ORDER BY created_at DESC LIMIT 100");
  }

  @PostMapping("/admin/risk-rules")
  Object rules(@AuthenticationPrincipal Jwt admin, @Valid @RequestBody Rules rules) {
    return Map.of(
        "version",
        guardian.newRule(
            admin.getSubject(),
            null,
            rules.maxAmountMinor(),
            rules.reviewAmountMinor(),
            rules.maxPerMinute(),
            rules.windowSeconds()));
  }

  @PostMapping("/admin/customers/{id}/risk-rules")
  Object customerRules(
      @AuthenticationPrincipal Jwt admin, @PathVariable UUID id, @Valid @RequestBody Rules rules) {
    return Map.of(
        "version",
        guardian.newRule(
            admin.getSubject(),
            id,
            rules.maxAmountMinor(),
            rules.reviewAmountMinor(),
            rules.maxPerMinute(),
            rules.windowSeconds()));
  }

  @PostMapping("/admin/transactions/{id}/review")
  Object review(
      @AuthenticationPrincipal Jwt admin, @PathVariable UUID id, @RequestBody Review body) {
    var tx = operations.review(admin, id, body.approve());
    if (body.approve() && "FUNDING".equals(tx.get("kind"))) funding.startExisting(id);
    if (body.approve() && "WITHDRAWAL".equals(tx.get("kind")) && !provider.simulated())
      payouts.reviewed(id);
    return TransactionResponse.from(operations.row(id));
  }

  @PostMapping("/admin/transactions/{id}/reverse")
  Object reverse(
      @AuthenticationPrincipal Jwt admin,
      @PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key,
      @RequestParam String reference) {
    return TransactionResponse.from(operations.reverse(admin, id, key, reference));
  }

  @PostMapping("/admin/simulator/funding/{id}/{result}")
  Object simulate(
      @AuthenticationPrincipal Jwt admin, @PathVariable UUID id, @PathVariable String result) {
    if (!(provider instanceof FakePaystack fake) || !Set.of("success", "failed").contains(result))
      throw DomainFailure.denied();
    var tx = operations.row(id);
    fake.settle((String) tx.get("provider_reference"), result.equals("success"));
    customers.audit(admin.getSubject(), "SIMULATED_FUNDING", id.toString());
    funding.verifyReference((String) tx.get("provider_reference"));
    return TransactionResponse.from(operations.row(id));
  }

  @PostMapping("/admin/simulator/withdrawals/{id}/{result}")
  Object payout(
      @AuthenticationPrincipal Jwt admin, @PathVariable UUID id, @PathVariable String result) {
    if (!provider.simulated() || !Set.of("success", "failed").contains(result))
      throw DomainFailure.denied();
    customers.audit(admin.getSubject(), "SIMULATED_PAYOUT", id.toString());
    return TransactionResponse.from(
        operations.finishWithdrawal(id, result.equals("success"), true));
  }
}
