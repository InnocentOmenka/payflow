package com.innocodes.payflow.wallet.customer.api;

import com.innocodes.payflow.wallet.customer.application.CustomerService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/platform")
public class CustomerController {
  private final CustomerService customers;
  public CustomerController(CustomerService customers) { this.customers = customers; }
  public record Profile(
      @NotBlank @Size(max = 100) String displayName,
      @NotBlank @Email @Size(max = 254) String email) {}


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

}
