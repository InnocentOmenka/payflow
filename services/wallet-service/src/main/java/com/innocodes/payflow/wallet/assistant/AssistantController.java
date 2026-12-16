package com.innocodes.payflow.wallet.assistant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class AssistantController {
  final AssistantService assistant;

  public AssistantController(AssistantService assistant) {
    this.assistant = assistant;
  }

  public record Turn(
      @NotNull @Pattern(regexp = "user|assistant") String role,
      @NotBlank @Size(max = 4000) String content) {}

  /** Earlier turns are optional context for follow-ups; the server stores no conversation. */
  public record Question(
      @NotBlank @Size(max = 2000) String message, @Size(max = 6) List<@Valid Turn> history) {}

  @PostMapping("/customers/assistant")
  ResponseEntity<?> ask(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Question body) {
    var history =
        body.history() == null
            ? List.<AssistantService.Turn>of()
            : body.history().stream().map(t -> new AssistantService.Turn(t.role(), t.content())).toList();
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(assistant.ask(jwt, body.message(), history));
  }
}
