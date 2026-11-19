package com.innocodes.payflow.wallet.transfer.api;

import com.innocodes.payflow.wallet.transfer.application.WalletOperations;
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
@RequestMapping("/api/v1/platform")
public class TransferController {
  private final WalletOperations operations;
  public TransferController(WalletOperations operations) { this.operations = operations; }
  public record Movement(
      @NotNull UUID sourceWallet,
      @NotNull UUID destinationWallet,
      @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
      @Pattern(regexp = "NGN") @NotNull String currency,
      @Pattern(regexp = "[A-Za-z0-9_-]{8,100}") @NotNull String reference) {}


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

}
