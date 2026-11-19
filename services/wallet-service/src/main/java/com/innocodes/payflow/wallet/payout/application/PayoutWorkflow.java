package com.innocodes.payflow.wallet.payout.application;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.wallet.api.TransactionResponse;
import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.ledger.application.WalletAccounting;
import com.innocodes.payflow.wallet.transfer.application.WalletOperations;
import com.innocodes.payflow.wallet.guardian.application.Guardian;
import com.innocodes.payflow.wallet.paystack.PaystackProvider;

import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Durable intent precedes external mutation. A timeout never authorizes releasing a reservation.
 */
@Service
public class PayoutWorkflow {
  final JdbcTemplate db;
  final CustomerService customers;
  final WalletOperations operations;
  final WalletAccounting accounting;
  final PaystackProvider provider;
  final TransactionTemplate tx;
  final String integration;
  final JsonMapper json = JsonMapper.builder().build();

  public PayoutWorkflow(
      JdbcTemplate db,
      CustomerService customers,
      WalletOperations operations,
      WalletAccounting accounting,
      PaystackProvider provider,
      PlatformTransactionManager manager,
      @Value("${payflow.provider.integration-id:}") String integration) {
    this.db = db;
    this.customers = customers;
    this.operations = operations;
    this.accounting = accounting;
    this.provider = provider;
    this.tx = new TransactionTemplate(manager);
    this.integration = integration;
  }

  void enabled() {
    if (!provider.payoutsEnabled())
      throw new DomainFailure(HttpStatus.SERVICE_UNAVAILABLE, "PAYOUT_PROVIDER_NOT_CONFIGURED");
  }

  public Map<String, Object> recipient(Jwt actor, String key, String account, String bank) {
    enabled();
    if (!account.matches("[0-9]{10}") || !bank.matches("[0-9]{3,6}"))
      throw DomainFailure.conflict("INVALID_BANK_ACCOUNT");
    if (key == null || !key.matches("[A-Za-z0-9_-]{8,128}"))
      throw DomainFailure.conflict("INVALID_IDEMPOTENCY_KEY");
    UUID customer = customers.id(actor, true);
    String fingerprint = Guardian.hash(customer + ":" + bank + ":" + account);
    UUID id =
        tx.execute(
            s -> {
              operations.keyLock(customer, "recipient-" + Guardian.hash(key));
              var previous =
                  db.queryForList(
                      "SELECT * FROM payout_recipients WHERE customer_id=? AND (idempotency_key=?"
                          + " OR fingerprint=?)",
                      customer,
                      key,
                      fingerprint);
              if (!previous.isEmpty()) {
                var existing = previous.getFirst();
                if (!key.equals(existing.get("idempotency_key")))
                  throw DomainFailure.conflict("RECIPIENT_ALREADY_EXISTS");
                if (!fingerprint.equals(existing.get("fingerprint")))
                  throw DomainFailure.conflict("IDEMPOTENCY_CONFLICT");
                return (UUID) existing.get("id");
              }
              UUID created = UUID.randomUUID();
              db.update(
                  "INSERT INTO"
                      + " payout_recipients(id,customer_id,idempotency_key,fingerprint,bank_code,last4,status)"
                      + " VALUES(?,?,?,?,?,?,'CREATING')",
                  created,
                  customer,
                  key,
                  fingerprint,
                  bank,
                  account.substring(6));
              return created;
            });
    // One caller claims creation; UNKNOWN is never blindly POSTed again.
    if (db.update(
            "UPDATE payout_recipients SET status='UNKNOWN' WHERE id=? AND status='CREATING'", id)
        == 1) {
      var result = provider.createRecipient(account, bank);
      if (!bank.equals(result.bankCode()) || !account.substring(6).equals(result.last4()))
        throw DomainFailure.conflict("RECIPIENT_RESULT_MISMATCH");
      db.update(
          "UPDATE payout_recipients SET provider_code=?,status='READY' WHERE id=?",
          result.code(),
          id);
      customers.audit(actor.getSubject(), "PAYOUT_RECIPIENT_CREATED", id.toString());
    }
    return db.queryForMap(
        "SELECT id,provider_code AS recipient_code,bank_code,last4,status,created_at FROM"
            + " payout_recipients WHERE id=?",
        id);
  }

  public List<Map<String, Object>> recipients(Jwt actor) {
    return db.queryForList(
        "SELECT id,provider_code AS recipient_code,bank_code,last4,status,created_at FROM"
            + " payout_recipients WHERE customer_id=? ORDER BY created_at DESC LIMIT 100",
        customers.id(actor, false));
  }

  public Map<String, Object> initiate(
      Jwt actor, String key, String reference, UUID wallet, long amount, String recipient) {
    enabled();
    UUID customer = customers.id(actor, true);
    UUID id =
        tx.execute(
            s -> {
              if (db.queryForObject(
                      "SELECT count(*) FROM payout_recipients WHERE customer_id=? AND"
                          + " provider_code=? AND status='READY'",
                      Long.class,
                      customer,
                      recipient)
                  != 1) throw DomainFailure.denied();
              var transaction =
                  operations.withdraw(actor, key, reference, wallet, amount, recipient);
              UUID created = (UUID) transaction.get("id");
              db.update(
                  "INSERT INTO payout_attempts(transaction_id,provider_reference,status)"
                      + " VALUES(?,?,?) ON CONFLICT DO NOTHING",
                  created,
                  "pw-" + created,
                  "REVIEW".equals(transaction.get("status")) ? "REVIEW" : "PREPARED");
              db.update(
                  "UPDATE wallet_transactions SET provider_reference=? WHERE id=? AND"
                      + " provider_reference IS NULL",
                  "pw-" + created,
                  created);
              return created;
            });
    dispatch(id);
    return operations.get(actor, id);
  }

  public void reviewed(UUID id) {
    db.update(
        "UPDATE payout_attempts a SET status='PREPARED' FROM wallet_transactions t WHERE"
            + " a.transaction_id=t.id AND t.id=? AND a.status='REVIEW' AND t.status='PENDING'",
        id);
    dispatch(id);
  }

  void dispatch(UUID id) {
    if (db.update(
            "UPDATE payout_attempts SET status='UNKNOWN',updated_at=now() WHERE transaction_id=?"
                + " AND status='PREPARED'",
            id)
        != 1) return;
    var intent =
        db.queryForMap(
            "SELECT t.amount,t.payout_recipient,a.provider_reference FROM payout_attempts a JOIN"
                + " wallet_transactions t ON t.id=a.transaction_id WHERE t.id=?",
            id);
    var acknowledgement =
        provider.initiateTransfer(
            (String) intent.get("provider_reference"),
            ((Number) intent.get("amount")).longValue(),
            (String) intent.get("payout_recipient"));
    db.update(
        "UPDATE payout_attempts SET status='PENDING',transfer_code=?,updated_at=now() WHERE"
            + " transaction_id=? AND status='UNKNOWN'",
        acknowledgement.transferCode(),
        id);
    // Even an initialization response saying success does not settle money.
  }

  public Map<String, Object> verify(Jwt actor, UUID id) {
    var owned = operations.get(actor, id);
    if (!"WITHDRAWAL".equals(owned.get("kind"))) throw DomainFailure.denied();
    verifyReference((String) owned.get("provider_reference"));
    return operations.get(actor, id);
  }

  public Map<String, Object> status(Jwt actor, UUID id) {
    var owned = operations.get(actor, id);
    var states =
        db.queryForList(
            "SELECT provider_reference,status,next_attempt_at,updated_at FROM payout_attempts WHERE"
                + " transaction_id=?",
            id);
    return Map.of("transaction", TransactionResponse.from(owned), "provider", states);
  }

  public void verifyReference(String reference) {
    enabled();
    var rows =
        db.queryForList(
            "SELECT t.*,a.status AS payout_status,a.transfer_code FROM payout_attempts a JOIN"
                + " wallet_transactions t ON t.id=a.transaction_id WHERE a.provider_reference=?",
            reference);
    if (rows.size() != 1) throw DomainFailure.denied();
    var expected = rows.getFirst();
    var verified = provider.verifyTransfer(reference);
    if (!verified.testDomain()
        || !integration.equals(verified.integration())
        || !reference.equals(verified.reference())
        || verified.amountMinor() != ((Number) expected.get("amount")).longValue()
        || !"NGN".equals(verified.currency())
        || !verified.recipientCode().equals(expected.get("payout_recipient"))
        || verified.transferCode().isBlank()
        || (expected.get("transfer_code") != null
            && !expected.get("transfer_code").equals(verified.transferCode())))
      throw DomainFailure.conflict("PAYOUT_RESULT_MISMATCH");
    tx.executeWithoutResult(
        s -> {
          var attempt =
              db.queryForMap(
                  "SELECT * FROM payout_attempts WHERE transaction_id=? FOR UPDATE",
                  expected.get("id"));
          var transaction =
              db.queryForMap(
                  "SELECT * FROM wallet_transactions WHERE id=? FOR UPDATE", expected.get("id"));
          String state = (String) attempt.get("status"), result = verified.status();
          UUID id = (UUID) transaction.get("id");
          if (!Set.of("success", "failed", "reversed").contains(result)) return;
          if (state.equals("REVERSED") || state.equals("REVIEW")) return;
          if (state.equals("SUCCESSFUL")) {
            if (result.equals("success")) return;
            if (result.equals("reversed")) {
              accounting.post(
                  id,
                  "PAYOUT_REVERSAL",
                  WalletAccounting.CLEARING,
                  accounting.account((UUID) transaction.get("source_wallet"), "AVAILABLE"),
                  verified.amountMinor());
              operations.terminal(id, "REVERSED");
              db.update(
                  "UPDATE payout_attempts SET status='REVERSED',updated_at=now() WHERE"
                      + " transaction_id=?",
                  id);
            } else conflict(id);
            return;
          }
          if (state.equals("FAILED")) {
            if (result.equals("success")) conflict(id);
            return;
          }
          operations.finishWithdrawal(id, result.equals("success"), false);
          db.update(
              "UPDATE payout_attempts SET status=?,transfer_code=?,updated_at=now() WHERE"
                  + " transaction_id=?",
              result.equals("success") ? "SUCCESSFUL" : "FAILED",
              verified.transferCode(),
              id);
        });
  }

  void conflict(UUID id) {
    db.update(
        "UPDATE payout_attempts SET status='REVIEW',updated_at=now() WHERE transaction_id=?", id);
    customers.audit("provider", "PAYOUT_TERMINAL_CONFLICT", id.toString());
  }

  public void webhook(byte[] raw) {
    var event = json.readTree(raw);
    if (!Set.of("transfer.success", "transfer.failed", "transfer.reversed")
        .contains(event.path("event").asText())) return;
    String reference = event.path("data").path("reference").asText();
    if (!reference.matches("pw-[a-f0-9-]{36}"))
      throw DomainFailure.conflict("INVALID_PAYOUT_REFERENCE");
    verifyReference(
        reference); // Signed events wake verification, never directly settle or release.
  }

  @Scheduled(fixedDelayString = "${payflow.payout.reconciliation-ms:60000}")
  public void reconcile() {
    if (!provider.payoutsEnabled()) return;
    var pending =
        db.queryForList(
            "SELECT a.transaction_id,a.provider_reference,a.status FROM payout_attempts a JOIN"
                + " wallet_transactions t ON t.id=a.transaction_id WHERE a.next_attempt_at<=now()"
                + " AND (a.status IN ('PREPARED','UNKNOWN','PENDING','SUCCESSFUL') OR"
                + " (a.status='REVIEW' AND t.status='PENDING')) ORDER BY a.next_attempt_at LIMIT"
                + " 50");
    for (var row : pending) {
      UUID id = (UUID) row.get("transaction_id");
      try {
        if ("PREPARED".equals(row.get("status"))) dispatch(id);
        else if ("REVIEW".equals(row.get("status"))) reviewed(id);
        else verifyReference((String) row.get("provider_reference"));
      } catch (RuntimeException unavailable) {
        /* Keep funds reserved; no raw provider data logged. */
      } finally {
        db.update(
            "UPDATE payout_attempts SET attempts=attempts+1,next_attempt_at=now()+(CASE WHEN"
                + " status='SUCCESSFUL' THEN 86400 ELSE LEAST(3600,30*power(2,LEAST(attempts,7)))"
                + " END * interval '1 second') WHERE transaction_id=?",
            id);
      }
    }
  }
}
