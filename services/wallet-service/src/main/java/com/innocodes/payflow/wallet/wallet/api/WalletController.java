package com.innocodes.payflow.wallet.wallet.api;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.ledger.application.WalletAccounting;
import com.innocodes.payflow.wallet.transfer.application.WalletOperations;
import com.innocodes.payflow.wallet.funding.application.FundingWorkflow;
import com.innocodes.payflow.wallet.payout.application.PayoutWorkflow;
import com.innocodes.payflow.wallet.guardian.application.Guardian;
import com.innocodes.payflow.wallet.paystack.infrastructure.FakePaystack;
import com.innocodes.payflow.wallet.paystack.PaystackProvider;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class WalletController {
  final io.micrometer.prometheusmetrics.PrometheusMeterRegistry prometheus;
  final Guardian guardian;

  final CustomerService customers;
  final WalletOperations operations;
  final FundingWorkflow funding;
  final PaystackProvider provider;
  final WalletAccounting accounting;
  final JdbcTemplate db;
  final PayoutWorkflow payouts;

  public WalletController(
      CustomerService customers,
      WalletOperations operations,
      FundingWorkflow funding,
      PaystackProvider provider,
      WalletAccounting accounting,
      JdbcTemplate db,
      Guardian guardian,
      io.micrometer.prometheusmetrics.PrometheusMeterRegistry prometheus,
      PayoutWorkflow payouts) {
    this.customers = customers;
    this.operations = operations;
    this.funding = funding;
    this.provider = provider;
    this.accounting = accounting;
    this.db = db;
    this.guardian = guardian;
    this.prometheus = prometheus;
    this.payouts = payouts;
  }

  public record Review(boolean approve) {}

  public record Rules(
      @Positive long maxAmountMinor,
      @Positive long reviewAmountMinor,
      @Min(1) @Max(1000) int maxPerMinute,
      @Min(1) @Max(3600) int windowSeconds) {}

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

  @GetMapping(value = "/platform/metrics", produces = "text/plain; version=0.0.4; charset=utf-8")
  String metrics() {
    return prometheus.scrape();
  }

  @GetMapping("/platform/support/status/{reference}")
  Object support(@AuthenticationPrincipal Jwt jwt, @PathVariable String reference) {
    customers.audit(jwt.getSubject(), "SUPPORT_STATUS_READ", Guardian.hash(reference));
    return db.queryForList(
        "SELECT reference,kind,status,currency,created_at FROM wallet_transactions WHERE"
            + " reference=?",
        reference);
  }

  @PostMapping("/platform/admin/wallets/{id}/reopen")
  void reopen(@AuthenticationPrincipal Jwt admin, @PathVariable UUID id) {
    customers.reopenWallet(admin, id);
  }

  @PostMapping("/platform/admin/customers/{id}/{status}")
  void status(
      @AuthenticationPrincipal Jwt admin, @PathVariable UUID id, @PathVariable String status) {
    customers.status(admin, id, status);
  }

  @GetMapping("/platform/admin/reconciliation")
  Object reconcile() {
    return accounting.reconcile();
  }

  @GetMapping("/platform/admin/risk-decisions")
  Object decisions() {
    return db.queryForList(
        "SELECT id,reference,rule_version,decision,score,reasons,created_at FROM risk_decisions"
            + " ORDER BY created_at DESC LIMIT 100");
  }

  @PostMapping("/platform/admin/risk-rules")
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

  @PostMapping("/platform/admin/customers/{id}/risk-rules")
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

  @PostMapping("/platform/admin/transactions/{id}/review")
  Object review(
      @AuthenticationPrincipal Jwt admin, @PathVariable UUID id, @RequestBody Review body) {
    var tx = operations.review(admin, id, body.approve());
    if (body.approve() && "FUNDING".equals(tx.get("kind"))) funding.startExisting(id);
    if (body.approve() && "WITHDRAWAL".equals(tx.get("kind")) && !provider.simulated())
      payouts.reviewed(id);
    return TransactionResponse.from(operations.row(id));
  }

  @PostMapping("/platform/admin/transactions/{id}/reverse")
  Object reverse(
      @AuthenticationPrincipal Jwt admin,
      @PathVariable UUID id,
      @RequestHeader("Idempotency-Key") String key,
      @RequestParam String reference) {
    return TransactionResponse.from(operations.reverse(admin, id, key, reference));
  }

  @PostMapping("/platform/admin/simulator/funding/{id}/{result}")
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

  @PostMapping("/platform/admin/simulator/withdrawals/{id}/{result}")
  Object payout(
      @AuthenticationPrincipal Jwt admin, @PathVariable UUID id, @PathVariable String result) {
    if (!provider.simulated() || !Set.of("success", "failed").contains(result))
      throw DomainFailure.denied();
    customers.audit(admin.getSubject(), "SIMULATED_PAYOUT", id.toString());
    return TransactionResponse.from(
        operations.finishWithdrawal(id, result.equals("success"), true));
  }
}
