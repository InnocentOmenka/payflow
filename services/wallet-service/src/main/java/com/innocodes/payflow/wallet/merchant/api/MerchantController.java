package com.innocodes.payflow.wallet.merchant.api;

import com.innocodes.payflow.wallet.merchant.application.MerchantDirectory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class MerchantController {
  static final String CODE = "[A-Za-z0-9][A-Za-z0-9-]{2,31}";
  final MerchantDirectory directory;

  public MerchantController(MerchantDirectory directory) {
    this.directory = directory;
  }

  public record Mapping(
      @NotNull @Pattern(regexp = CODE) String code,
      @NotBlank @Size(max = 100) String displayName,
      @NotNull UUID walletId) {}

  public record Lookup(@NotNull @Pattern(regexp = CODE) String code) {}

  @PostMapping("/platform/admin/merchants")
  @ResponseStatus(HttpStatus.CREATED)
  Object map(@AuthenticationPrincipal Jwt admin, @Valid @RequestBody Mapping body) {
    return directory.map(admin, body.code(), body.displayName().strip(), body.walletId());
  }

  @PostMapping("/platform/admin/merchants/{code}/{status}")
  Object status(
      @AuthenticationPrincipal Jwt admin, @PathVariable String code, @PathVariable String status) {
    return directory.status(admin, code, status);
  }

  @PostMapping("/merchant-payments/resolve")
  Object resolve(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Lookup body) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(directory.resolve(jwt, body.code()));
  }
}
