package com.innocodes.payflow.wallet.wallet.api;

import java.util.Map;
import java.util.UUID;

/**
 * Public receipt. Internal idempotency hashes, customer identifiers and payout tokens stay private.
 */
public record TransactionResponse(
    UUID id,
    String reference,
    String kind,
    String status,
    long amount_minor,
    String currency,
    UUID source_wallet,
    UUID destination_wallet,
    boolean simulated,
    String provider_reference,
    String authorization_url,
    String created_at,
    String updated_at) {
  public static TransactionResponse from(Map<String, Object> row) {
    return new TransactionResponse(
        (UUID) row.get("id"),
        text(row, "reference"),
        text(row, "kind"),
        text(row, "status"),
        ((Number) row.get("amount")).longValue(),
        text(row, "currency"),
        (UUID) row.get("source_wallet"),
        (UUID) row.get("destination_wallet"),
        Boolean.TRUE.equals(row.get("simulated")),
        text(row, "provider_reference"),
        text(row, "provider_url"),
        text(row, "created_at"),
        text(row, "updated_at"));
  }

  private static String text(Map<String, Object> row, String name) {
    return row.get(name) == null ? null : row.get(name).toString();
  }
}
