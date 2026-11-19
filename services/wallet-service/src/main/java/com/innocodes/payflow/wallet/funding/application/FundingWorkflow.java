package com.innocodes.payflow.wallet.funding.application;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.ledger.application.WalletAccounting;
import com.innocodes.payflow.wallet.transfer.application.WalletOperations;
import com.innocodes.payflow.wallet.guardian.application.Guardian;
import com.innocodes.payflow.wallet.paystack.PaystackProvider;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
public class FundingWorkflow {
  final JdbcTemplate db;
  final WalletOperations operations;
  final WalletAccounting accounting;
  final CustomerService customers;
  final PaystackProvider provider;
  final TransactionTemplate transaction;
  final String integration;
  final JsonMapper json = JsonMapper.builder().build();

  public FundingWorkflow(
      JdbcTemplate db,
      WalletOperations operations,
      WalletAccounting accounting,
      CustomerService customers,
      PaystackProvider provider,
      PlatformTransactionManager manager,
      @Value("${payflow.provider.integration-id:}") String integration) {
    this.db = db;
    this.operations = operations;
    this.accounting = accounting;
    this.customers = customers;
    this.provider = provider;
    transaction = new TransactionTemplate(manager);
    this.integration = integration;
  }

  public Map<String, Object> initialize(Jwt jwt, String key, String ref, UUID wallet, long minor) {
    var tx = operations.funding(jwt, key, ref, wallet, minor);
    UUID id = (UUID) tx.get("id");
    startExisting(id);
    return operations.get(jwt, id);
  }

  public void startExisting(UUID id) {
    var tx =
        db.queryForMap(
            "SELECT t.*,t.funding_email AS email FROM wallet_transactions t"
                + " WHERE t.id=? AND t.kind='FUNDING'",
            id);
    // Persist uncertainty BEFORE external mutation; never blindly retry an initialization timeout.
    int claimed =
        db.update(
            "UPDATE wallet_transactions SET status='UNKNOWN',simulated=?,updated_at=now() WHERE"
                + " id=? AND status='PENDING' AND provider_url IS NULL",
            provider.simulated(),
            id);
    if (claimed == 1) {
      var initialized =
          provider.initialize(
              (String) tx.get("provider_reference"),
              ((Number) tx.get("amount")).longValue(),
              (String) tx.get("email"));
      db.update(
          "UPDATE wallet_transactions SET provider_url=?,status='PENDING',updated_at=now() WHERE"
              + " id=? AND status='UNKNOWN'",
          initialized.authorizationUrl(),
          id);
    }
  }

  public Map<String, Object> verify(Jwt jwt, UUID id) {
    var tx = operations.get(jwt, id);
    if (!tx.get("kind").equals("FUNDING")) throw DomainFailure.denied();
    verifyReference((String) tx.get("provider_reference"));
    return operations.get(jwt, id);
  }

  public void verifyReference(String reference) {
    var rows =
        db.queryForList(
            "SELECT t.*,t.funding_email AS email FROM wallet_transactions t"
                + " WHERE t.provider_reference=? AND t.kind='FUNDING'",
            reference);
    if (rows.size() != 1) throw DomainFailure.denied();
    var tx = rows.getFirst();
    if (tx.get("status").equals("SUCCESSFUL") || tx.get("status").equals("REVIEW")) return;
    var verified = provider.verify(reference);
    if (!reference.equals(verified.reference())
        || verified.amountMinor() != ((Number) tx.get("amount")).longValue()
        || !"NGN".equals(verified.currency())
        || !((String) tx.get("email")).equalsIgnoreCase(verified.email())
        || verified.simulated() != (Boolean) tx.get("simulated")
        || !(verified.simulated() ? "FAKE" : integration).equals(verified.integration()))
      throw DomainFailure.conflict("PROVIDER_RESULT_MISMATCH");
    transaction.executeWithoutResult(
        s -> {
          var current =
              db.queryForMap(
                  "SELECT * FROM wallet_transactions WHERE id=? FOR UPDATE", tx.get("id"));
          if (current.get("status").equals("SUCCESSFUL")) return;
          if (current.get("status").equals("FAILED") && !verified.status().equals("success"))
            return;
          if (!Set.of("success", "failed", "abandoned").contains(verified.status())) return;
          UUID id = (UUID) tx.get("id");
          if (verified.status().equals("success")) {
            UUID wallet = (UUID) tx.get("destination_wallet");
            accounting.requireDestination(wallet);
            accounting.post(
                id,
                "FUNDING",
                WalletAccounting.CLEARING,
                accounting.account(wallet, "AVAILABLE"),
                verified.amountMinor());
            operations.terminal(id, "SUCCESSFUL");
          } else operations.terminal(id, "FAILED");
        });
  }

  public void webhook(byte[] body) {
    var event = json.readTree(body);
    String type = event.path("event").asText();
    if (!type.equals("charge.success")) return;
    String ref = event.path("data").path("reference").asText();
    String eventId = event.path("data").path("id").asText();
    if (eventId.isBlank() || eventId.length() > 160 || !ref.matches("PF-[a-f0-9-]{36}"))
      throw DomainFailure.conflict("INVALID_WEBHOOK");
    String receipt = type + ":" + eventId,
        hash = Guardian.hash(new String(body, java.nio.charset.StandardCharsets.UTF_8));
    var existing =
        db.queryForList("SELECT * FROM webhook_receipts WHERE provider_event_id=?", receipt);
    if (!existing.isEmpty()
        && (!existing.getFirst().get("body_hash").equals(hash)
            || !existing.getFirst().get("reference").equals(ref)))
      throw DomainFailure.conflict("WEBHOOK_CONFLICT");
    verifyReference(ref); // Browser callback or webhook payload alone can never credit a wallet.
    db.update(
        "INSERT INTO webhook_receipts(provider_event_id,reference,body_hash) VALUES(?,?,?) ON"
            + " CONFLICT DO NOTHING",
        receipt,
        ref,
        hash);
  }

  @Scheduled(fixedDelayString = "${payflow.reconciliation.interval-ms:60000}")
  public void reconcile() {
    var references =
        db.queryForList(
            "SELECT provider_reference FROM wallet_transactions WHERE kind='FUNDING' AND status IN"
                + " ('PENDING','UNKNOWN') AND next_reconcile_at<=now() AND"
                + " updated_at<now()-interval '30 seconds' ORDER BY next_reconcile_at LIMIT 50",
            String.class);
    for (String ref : references)
      try {
        verifyReference(ref);
      } catch (RuntimeException unavailable) {
        /* Durable uncertainty remains; no raw provider body/PII is logged. */
      } finally {
        db.update(
            "UPDATE wallet_transactions SET"
                + " reconcile_attempts=reconcile_attempts+1,next_reconcile_at=now()+(LEAST(3600,30*power(2,LEAST(reconcile_attempts,7)))"
                + " * interval '1 second') WHERE provider_reference=?",
            ref);
      }
  }
}
