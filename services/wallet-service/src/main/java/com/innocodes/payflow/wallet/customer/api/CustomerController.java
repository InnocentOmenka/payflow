package com.innocodes.payflow.wallet.customer.api;

import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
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

  /** A handle must contain a letter, so it can never be mistaken for a phone or account number. */
  static final String HANDLE = "(?=.*[A-Za-z])[A-Za-z0-9][A-Za-z0-9_]{5,31}";

  public record Handle(@NotNull @Pattern(regexp = HANDLE) String handle) {}

  public record Phone(@NotNull @Pattern(regexp = "[0-9+()\\s-]{10,20}") String phone) {}

  /** {@code recipient} is a handle, phone or account number; {@code handle} is the older field. */
  public record Lookup(
      @Pattern(regexp = "[A-Za-z0-9_+()\\s-]{6,32}") String recipient,
      @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_]{5,31}") String handle) {
    String value() {
      return recipient != null ? recipient : handle;
    }
  }

  @PutMapping("/customers/handle")
  Object registerHandle(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Handle body) {
    return customers.registerHandle(jwt, body.handle());
  }

  @PutMapping("/customers/phone")
  Object registerPhone(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Phone body) {
    return customers.registerPhone(jwt, body.phone());
  }

  @PostMapping("/customers/recipients/resolve")
  Object resolveRecipient(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Lookup body) {
    if (body.value() == null)
      throw new DomainFailure(HttpStatus.BAD_REQUEST, "RECIPIENT_REQUIRED");
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(customers.resolveRecipient(jwt, body.value()));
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
