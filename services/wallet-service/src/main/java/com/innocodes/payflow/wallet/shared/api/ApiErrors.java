package com.innocodes.payflow.wallet.shared.api;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;

import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class ApiErrors {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ApiErrors.class);

  @ExceptionHandler(DomainFailure.class)
  ResponseEntity<?> domain(DomainFailure e) {
    return ResponseEntity.status(e.status).body(Map.of("code", e.code, "message", e.code));
  }

  @ExceptionHandler({
    MethodArgumentNotValidException.class,
    org.springframework.web.bind.ServletRequestBindingException.class,
    org.springframework.http.converter.HttpMessageNotReadableException.class,
    org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class
  })
  ResponseEntity<?> validation(Exception e) {
    return ResponseEntity.badRequest().body(Map.of("code", "INVALID_REQUEST"));
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  ResponseEntity<?> conflict(Exception e) {
    return ResponseEntity.status(409).body(Map.of("code", "CONSTRAINT_CONFLICT"));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<?> unavailable(Exception e) {
    log.error(
        "Wallet request failed type={} correlation={}",
        e.getClass().getSimpleName(),
        org.slf4j.MDC.get("correlationId"));
    return ResponseEntity.status(503).body(Map.of("code", "SERVICE_UNAVAILABLE"));
  }
}
