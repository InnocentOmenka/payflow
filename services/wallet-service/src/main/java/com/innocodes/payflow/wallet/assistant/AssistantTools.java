package com.innocodes.payflow.wallet.assistant;

import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.transfer.application.WalletOperations;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Executes the read-only tools the model may request.
 *
 * <p>Every tool calls the same service methods the customer's own API uses, passing the
 * customer's JWT. Ownership is therefore enforced by existing, tested code: a model request can
 * only ever read the authenticated customer's data. Results are minimised (no wallet ids, emails
 * or provider references) and amounts are pre-formatted so the model never does arithmetic.
 */
@Component
public class AssistantTools {
  static final Set<String> STATUSES =
      Set.of("PENDING", "REVIEW", "SUCCESSFUL", "FAILED", "UNKNOWN", "REVERSED");
  final CustomerService customers;
  final WalletOperations operations;
  final JsonMapper json = JsonMapper.builder().build();

  public AssistantTools(CustomerService customers, WalletOperations operations) {
    this.customers = customers;
    this.operations = operations;
  }

  /** Runs one tool for the customer and returns its JSON result. Rejects anything off-list. */
  public String run(Jwt customer, String name, Map<String, Object> args) {
    Object result =
        switch (name) {
          case "get_wallet_balance" -> {
            requireOnly(args, Set.of());
            yield balance(customer);
          }
          case "list_recent_transactions" -> {
            requireOnly(args, Set.of("limit", "status"));
            int limit = args.get("limit") instanceof Integer n && n >= 1 && n <= 10 ? n : invalidLimit(args);
            String status = (String) args.get("status");
            if (status != null && !STATUSES.contains(status)) throw rejected();
            yield transactions(customer, operations.history(customer, 0, limit, status));
          }
          case "get_transaction" -> {
            requireOnly(args, Set.of("reference"));
            if (!(args.get("reference") instanceof String ref) || !ref.matches("[A-Za-z0-9_-]{8,100}"))
              throw rejected();
            var rows = transactions(customer, operations.history(customer, 0, 1, null, ref));
            yield rows.isEmpty() ? Map.of("error", "NOT_FOUND") : rows.getFirst();
          }
          default -> throw rejected();
        };
    return json.writeValueAsString(result);
  }

  Map<String, Object> balance(Jwt customer) {
    var wallet =
        customers.wallets(customer).stream()
            .filter(w -> "NGN".equals(w.get("currency")))
            .findFirst()
            .orElseThrow(DomainFailure::denied);
    var result = new LinkedHashMap<String, Object>(Map.of("currency", "NGN"));
    @SuppressWarnings("unchecked")
    var buckets =
        (List<Map<String, Object>>) customers.wallet(customer, (UUID) wallet.get("id")).get("buckets");
    for (var bucket : buckets)
      result.put(
          ((String) bucket.get("bucket")).toLowerCase(Locale.ROOT),
          naira(((Number) bucket.get("balance_minor")).longValue()));
    return result;
  }

  List<Map<String, Object>> transactions(Jwt customer, List<Map<String, Object>> rows) {
    Set<Object> own = new HashSet<>();
    customers.wallets(customer).forEach(w -> own.add(w.get("id")));
    return rows.stream()
        .map(
            t -> {
              boolean incoming =
                  own.contains(t.get("destination_wallet")) && !own.contains(t.get("source_wallet"));
              return (Map<String, Object>)
                  new LinkedHashMap<String, Object>(
                      Map.of(
                          "reference", t.get("reference"),
                          "kind", t.get("kind"),
                          "status", t.get("status"),
                          "direction", incoming ? "IN" : "OUT",
                          "amount", naira(((Number) t.get("amount_minor")).longValue()),
                          "created_at", String.valueOf(t.get("created_at"))));
            })
        .toList();
  }

  /** Kobo to a display string, e.g. 1250000 -> "₦12,500.00". */
  static String naira(long minor) {
    return "₦" + String.format(Locale.US, "%,.2f", BigDecimal.valueOf(minor, 2));
  }

  static void requireOnly(Map<String, Object> args, Set<String> allowed) {
    if (!allowed.containsAll(args.keySet())) throw rejected();
  }

  static int invalidLimit(Map<String, Object> args) {
    if (args.containsKey("limit")) throw rejected();
    return 5;
  }

  static DomainFailure rejected() {
    return new DomainFailure(HttpStatus.SERVICE_UNAVAILABLE, "ASSISTANT_UNAVAILABLE");
  }
}
