package com.innocodes.payflow.wallet.customer.api;

import com.innocodes.payflow.wallet.customer.application.CustomerService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class CustomerController {
  private final CustomerService customers;
  public CustomerController(CustomerService customers) { this.customers = customers; }
  public record Profile(
      @NotBlank @Size(max = 100) String displayName,
      @NotBlank @Email @Size(max = 254) String email) {}

  public record Handle(@NotNull @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_]{5,31}") String handle) {}

  @PutMapping("/customers/handle")
  Object registerHandle(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Handle body) {
    return customers.registerHandle(jwt, body.handle());
  }

  @PostMapping("/customers/recipients/resolve")
  Object resolveRecipient(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Handle body) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(customers.resolveRecipient(jwt, body.handle()));
  }


  @PostMapping("/customers")
  Object register(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Profile body) {
    return customers.register(jwt, body.displayName(), body.email());
  }

  @GetMapping("/customers")
  Object profile(@AuthenticationPrincipal Jwt jwt) {
    return customers.profile(jwt);
  }

  @PutMapping("/customers")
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
