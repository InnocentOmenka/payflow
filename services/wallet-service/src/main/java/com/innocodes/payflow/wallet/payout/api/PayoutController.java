package com.innocodes.payflow.wallet.payout.api;

import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.payout.application.PayoutWorkflow;
import com.innocodes.payflow.wallet.paystack.PaystackProvider;
import com.innocodes.payflow.wallet.transfer.application.WalletOperations;
import com.innocodes.payflow.wallet.shared.domain.Money;
import com.innocodes.payflow.wallet.wallet.api.TransactionResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class PayoutController {
  private final WalletOperations operations;
  private final PayoutWorkflow payouts;
  private final PaystackProvider provider;
  private final CustomerService customers;

  public PayoutController(
      WalletOperations operations,
      PayoutWorkflow payouts,
      PaystackProvider provider,
      CustomerService customers) {
    this.operations = operations;
    this.payouts = payouts;
    this.provider = provider;
    this.customers = customers;
  }

  public record Withdrawal(
      @NotNull UUID walletId,
      @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
      @NotNull @Pattern(regexp = "NGN") String currency,
      @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{8,100}") String reference,
      @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{4,100}") String recipientCode) {}


  @PostMapping("/withdrawals")
  public Object withdraw(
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

  /** Bank name enquiry (NUBAN + bank code), audited because it reveals an account holder's name. */
  @PostMapping("/withdrawal-recipients/resolve")
  Object resolveBankAccount(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody RecipientRequest body) {
    customers.id(jwt, true);
    String target = body.bankCode() + ":" + body.accountNumber().substring(6);
    try {
      var account = provider.resolveAccount(body.accountNumber(), body.bankCode());
      customers.audit(jwt.getSubject(), "BANK_ACCOUNT_LOOKUP", target);
      return ResponseEntity.ok()
          .cacheControl(CacheControl.noStore())
          .body(Map.of(
              "account_number", account.accountNumber(),
              "bank_code", account.bankCode(),
              "account_name", account.accountName(),
              "simulated", account.simulated()));
    } catch (RuntimeException e) {
      customers.audit(jwt.getSubject(), "BANK_ACCOUNT_LOOKUP_FAILED", target);
      throw e;
    }
  }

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

}
