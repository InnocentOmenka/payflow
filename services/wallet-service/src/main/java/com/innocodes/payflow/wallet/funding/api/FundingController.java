package com.innocodes.payflow.wallet.funding.api;

import com.innocodes.payflow.wallet.funding.application.FundingWorkflow;
import com.innocodes.payflow.wallet.payout.application.PayoutWorkflow;
import com.innocodes.payflow.wallet.paystack.infrastructure.WebhookVerifier;
import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.shared.domain.Money;
import com.innocodes.payflow.wallet.wallet.api.TransactionResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class FundingController {
  private final FundingWorkflow funding;
  private final PayoutWorkflow payouts;
  private final WebhookVerifier webhook;
  public FundingController(FundingWorkflow funding, PayoutWorkflow payouts, WebhookVerifier webhook) {
    this.funding = funding; this.payouts = payouts; this.webhook = webhook;
  }
  public record Fund(
      @NotNull UUID walletId,
      @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
      @NotNull @Pattern(regexp = "NGN") String currency,
      @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{8,100}") String reference) {}


  @PostMapping("/fundings")
  Object fund(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @Valid @RequestBody Fund body) {
    return TransactionResponse.from(
        funding.initialize(
            jwt, key, body.reference(), body.walletId(), Money.minor(body.amount())));
  }

  @PostMapping("/fundings/{id}/verify")
  Object verify(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
    return TransactionResponse.from(funding.verify(jwt, id));
  }

  @PostMapping("/platform/provider/webhook")
  void webhook(
      @RequestBody byte[] body,
      @RequestHeader(value = "Paystack-Signature", required = false) String signature,
      @RequestHeader(value = "x-paystack-signature", required = false) String legacy) {
    if (body.length > 65536) throw DomainFailure.conflict("WEBHOOK_TOO_LARGE");
    webhook.verify(body, signature, legacy);
    funding.webhook(body);
    payouts.webhook(body);
  }

}
