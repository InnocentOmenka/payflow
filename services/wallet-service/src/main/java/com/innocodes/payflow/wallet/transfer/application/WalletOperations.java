package com.innocodes.payflow.wallet.transfer.application;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.customer.application.CustomerService;
import com.innocodes.payflow.wallet.ledger.application.WalletAccounting;
import com.innocodes.payflow.wallet.guardian.application.Guardian;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class WalletOperations {
  final JdbcTemplate db;
  final CustomerService customers;
  final WalletAccounting accounting;
  final Guardian guardian;
  final MeterRegistry metrics;
  final JsonMapper json = JsonMapper.builder().build();

  public WalletOperations(
      JdbcTemplate db,
      CustomerService customers,
      WalletAccounting accounting,
      Guardian guardian,
      MeterRegistry metrics) {
    this.db = db;
    this.customers = customers;
    this.accounting = accounting;
    this.guardian = guardian;
    this.metrics = metrics;
  }

  public void keyLock(UUID customer, String key) {
    if (key == null || !key.matches("[A-Za-z0-9_-]{8,128}"))
      throw DomainFailure.conflict("INVALID_IDEMPOTENCY_KEY");
    db.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", customer + ":" + key);
  }

  public Map<String, Object> existing(UUID customer, String key, String hash) {
    var rows =
        db.queryForList(
            "SELECT * FROM wallet_transactions WHERE customer_id=? AND idempotency_key=?",
            customer,
            key);
    if (rows.isEmpty()) return null;
    if (!hash.equals(rows.getFirst().get("request_hash")))
      throw DomainFailure.conflict("IDEMPOTENCY_CONFLICT");
    return rows.getFirst();
  }

  public Map<String, Object> create(
      UUID customer,
      String key,
      String ref,
      String kind,
      long minor,
      UUID source,
      UUID destination) {
    if (ref == null || !ref.matches("[A-Za-z0-9_-]{8,100}"))
      throw DomainFailure.conflict("INVALID_REFERENCE");
    keyLock(customer, key);
    String hash =
        Guardian.hash(
            json.writeValueAsString(Arrays.asList(kind, ref, minor, source, destination)));
    var previous = existing(customer, key, hash);
    if (previous != null) return previous;
    if (db.queryForObject(
            "SELECT count(*) FROM wallet_transactions WHERE reference=?", Long.class, ref)
        > 0) throw DomainFailure.conflict("DUPLICATE_REFERENCE");
    var risk = guardian.assess(customer, ref, minor);
    if (risk.decision().equals("BLOCK")) throw DomainFailure.conflict("RISK_BLOCKED");
    UUID id = UUID.randomUUID();
    String status = risk.decision().equals("REVIEW") ? "REVIEW" : "PENDING";
    db.update(
        "INSERT INTO"
            + " wallet_transactions(id,customer_id,idempotency_key,request_hash,reference,kind,status,amount,currency,source_wallet,destination_wallet,simulated)"
            + " VALUES(?,?,?,?,?,?,?,?,'NGN',?,?,false)",
        id,
        customer,
        key,
        hash,
        ref,
        kind,
        status,
        minor,
        source,
        destination);
    event(id, "TransactionInitiated");
    return row(id);
  }

  public Map<String, Object> row(UUID id) {
    return db.queryForMap("SELECT * FROM wallet_transactions WHERE id=?", id);
  }

  public void event(UUID id, String type) {
    var tx = row(id);
    String body =
        json.writeValueAsString(
            Map.of(
                "schemaVersion",
                1,
                "eventId",
                UUID.randomUUID(),
                "transactionId",
                id,
                "type",
                type,
                "status",
                tx.get("status"),
                "amountMinor",
                tx.get("amount"),
                "currency",
                "NGN",
                "occurredAt",
                java.time.Instant.now().toString(),
                "correlationId",
                Objects.toString(org.slf4j.MDC.get("correlationId"), ""),
                "traceId",
                Objects.toString(org.slf4j.MDC.get("traceId"), "")));
    db.update(
        "INSERT INTO wallet_outbox(id,aggregate_id,event_type,payload) VALUES(?,?,?,?)",
        UUID.randomUUID(),
        id,
        type,
        body);
  }

  public void terminal(UUID id, String status) {
    db.update(
        "INSERT INTO customer_notifications(id,customer_id,transaction_id,status) SELECT"
            + " ?,customer_id,id,? FROM wallet_transactions WHERE id=? ON CONFLICT DO NOTHING",
        UUID.randomUUID(),
        status,
        id);
    db.update("UPDATE wallet_transactions SET status=?,updated_at=now() WHERE id=?", status, id);
    event(id, "Transaction" + status);
    metrics.counter("payflow.wallet.transactions", "status", status).increment();
  }

  @Transactional
  public Map<String, Object> transfer(
      Jwt actor,
      String key,
      String ref,
      UUID source,
      UUID destination,
      long minor,
      boolean merchant) {
    UUID customer = customers.id(actor, true);
    accounting.requireOwner(customer, source);
    accounting.requireDestination(destination);
    if (source.equals(destination)) throw DomainFailure.conflict("SELF_TRANSFER");
    if (merchant
        && db.queryForList(
                "SELECT merchant_id FROM merchant_wallets WHERE wallet_id=? AND status='ACTIVE' FOR SHARE",
                UUID.class,
                destination)
            .size() != 1) throw DomainFailure.denied();
    var tx =
        create(
            customer,
            key,
            ref,
            merchant ? "MERCHANT_PAYMENT" : "TRANSFER",
            minor,
            source,
            destination);
    if (!tx.get("status").equals("PENDING")) return tx;
    UUID id = (UUID) tx.get("id");
    if (merchant) {
      UUID merchantCustomer =
          db.queryForObject(
              "SELECT customer_id FROM merchant_wallets WHERE wallet_id=?",
              UUID.class,
              destination);
      var destinationRisk = guardian.assess(merchantCustomer, Guardian.hash(ref), minor);
      if (destinationRisk.decision().equals("BLOCK"))
        throw DomainFailure.conflict("MERCHANT_RISK_BLOCKED");
      if (destinationRisk.decision().equals("REVIEW")) {
        db.update("UPDATE wallet_transactions SET status='REVIEW' WHERE id=?", id);
        return row(id);
      }
    }
    accounting.post(
        id,
        "CAPTURE",
        accounting.account(source, "AVAILABLE"),
        accounting.account(destination, "AVAILABLE"),
        minor);
    terminal(id, "SUCCESSFUL");
    return row(id);
  }

  @Transactional
  public Map<String, Object> funding(Jwt actor, String key, String ref, UUID wallet, long minor) {
    UUID customer = customers.id(actor, true);
    accounting.requireOwner(customer, wallet);
    var tx = create(customer, key, ref, "FUNDING", minor, null, wallet);
    if (tx.get("provider_reference") == null) {
      db.update(
          "UPDATE wallet_transactions SET provider_reference=?,funding_email=(SELECT email FROM"
              + " customers WHERE id=?) WHERE id=?",
          "PF-" + tx.get("id"),
          customer,
          tx.get("id"));
      return row((UUID) tx.get("id"));
    }
    return tx;
  }

  @Transactional
  public Map<String, Object> withdraw(Jwt actor, String key, String ref, UUID wallet, long minor) {
    return withdraw(actor, key, ref, wallet, minor, "LOCAL-SIMULATOR");
  }

  @Transactional
  public Map<String, Object> withdraw(
      Jwt actor, String key, String ref, UUID wallet, long minor, String recipient) {
    if (recipient == null || !recipient.matches("[A-Za-z0-9_-]{4,100}"))
      throw DomainFailure.conflict("INVALID_RECIPIENT");
    UUID customer = customers.id(actor, true);
    accounting.requireOwner(customer, wallet);
    var tx = create(customer, key, ref, "WITHDRAWAL", minor, wallet, null);
    UUID id = (UUID) tx.get("id");
    if (tx.get("payout_recipient") != null && !tx.get("payout_recipient").equals(recipient))
      throw DomainFailure.conflict("IDEMPOTENCY_CONFLICT");
    if (tx.get("payout_recipient") == null)
      db.update("UPDATE wallet_transactions SET payout_recipient=? WHERE id=?", recipient, id);
    if (tx.get("status").equals("PENDING")
        && db.queryForObject("SELECT count(*) FROM journals WHERE transaction_id=?", Long.class, id)
            == 0)
      accounting.post(
          id,
          "RESERVE",
          accounting.account(wallet, "AVAILABLE"),
          accounting.account(wallet, "RESERVED"),
          minor);
    return row(id);
  }

  @Transactional
  public Map<String, Object> finishWithdrawal(UUID id, boolean success, boolean simulated) {
    var tx = db.queryForMap("SELECT * FROM wallet_transactions WHERE id=? FOR UPDATE", id);
    if (!tx.get("kind").equals("WITHDRAWAL")) throw DomainFailure.denied();
    String finalStatus = success ? "SUCCESSFUL" : "FAILED";
    if (!tx.get("status").equals("PENDING")) {
      if (tx.get("status").equals(finalStatus)) return tx;
      throw DomainFailure.conflict("WITHDRAWAL_STATE_CONFLICT");
    }
    UUID source = (UUID) tx.get("source_wallet");
    long minor = ((Number) tx.get("amount")).longValue();
    accounting.post(
        id,
        success ? "PAYOUT" : "RELEASE",
        accounting.account(source, "RESERVED"),
        success ? WalletAccounting.CLEARING : accounting.account(source, "AVAILABLE"),
        minor);
    db.update("UPDATE wallet_transactions SET simulated=? WHERE id=?", simulated, id);
    terminal(id, finalStatus);
    return row(id);
  }

  @Transactional
  public Map<String, Object> reverse(Jwt admin, UUID original, String key, String ref) {
    var old = db.queryForMap("SELECT * FROM wallet_transactions WHERE id=? FOR UPDATE", original);
    if (!Set.of("TRANSFER", "MERCHANT_PAYMENT").contains(old.get("kind"))
        || !old.get("status").equals("SUCCESSFUL")) throw DomainFailure.conflict("NOT_REVERSIBLE");
    UUID customer = (UUID) old.get("customer_id");
    keyLock(customer, key);
    String hash = Guardian.hash("REVERSAL:" + original + ":" + ref);
    var previous = existing(customer, key, hash);
    if (previous != null) return previous;
    if (db.queryForObject(
            "SELECT count(*) FROM wallet_transactions WHERE original_id=? AND kind='REVERSAL'",
            Long.class,
            original)
        > 0) throw DomainFailure.conflict("ALREADY_REVERSED");
    UUID id = UUID.randomUUID();
    UUID source = (UUID) old.get("destination_wallet"),
        destination = (UUID) old.get("source_wallet");
    accounting.requireDestination(source);
    accounting.requireDestination(destination);
    db.update(
        "INSERT INTO"
            + " wallet_transactions(id,customer_id,idempotency_key,request_hash,reference,kind,status,amount,currency,source_wallet,destination_wallet,original_id,simulated)"
            + " VALUES(?,?,?,?,?,'REVERSAL','PENDING',?,'NGN',?,?,?,false)",
        id,
        customer,
        key,
        hash,
        ref,
        old.get("amount"),
        source,
        destination,
        original);
    accounting.post(
        id,
        "REVERSAL",
        accounting.account(source, "AVAILABLE"),
        accounting.account(destination, "AVAILABLE"),
        ((Number) old.get("amount")).longValue());
    terminal(id, "SUCCESSFUL");
    customers.audit(admin.getSubject(), "TRANSFER_REVERSED", id.toString());
    return row(id);
  }

  @Transactional
  public Map<String, Object> review(Jwt admin, UUID id, boolean approve) {
    var tx = db.queryForMap("SELECT * FROM wallet_transactions WHERE id=? FOR UPDATE", id);
    if (!"REVIEW".equals(tx.get("status"))) throw DomainFailure.conflict("NOT_IN_REVIEW");
    customers.audit(
        admin.getSubject(), approve ? "REVIEW_APPROVED" : "REVIEW_REJECTED", id.toString());
    if (!approve) {
      terminal(id, "FAILED");
      return row(id);
    }
    UUID source = (UUID) tx.get("source_wallet"), destination = (UUID) tx.get("destination_wallet");
    long amount = ((Number) tx.get("amount")).longValue();
    if (source != null) accounting.requireOwner((UUID) tx.get("customer_id"), source);
    if (destination != null) accounting.requireDestination(destination);
    if (Set.of("TRANSFER", "MERCHANT_PAYMENT").contains(tx.get("kind"))) {
      if ("MERCHANT_PAYMENT".equals(tx.get("kind"))
          && db.queryForObject(
                  "SELECT count(*) FROM merchant_wallets WHERE wallet_id=? AND status='ACTIVE'",
                  Long.class,
                  destination)
              != 1) throw DomainFailure.denied();
      accounting.post(
          id,
          "CAPTURE",
          accounting.account(source, "AVAILABLE"),
          accounting.account(destination, "AVAILABLE"),
          amount);
      terminal(id, "SUCCESSFUL");
    } else {
      if ("WITHDRAWAL".equals(tx.get("kind")))
        accounting.post(
            id,
            "RESERVE",
            accounting.account(source, "AVAILABLE"),
            accounting.account(source, "RESERVED"),
            amount);
      db.update("UPDATE wallet_transactions SET status='PENDING',updated_at=now() WHERE id=?", id);
    }
    return row(id);
  }

  public Map<String, Object> get(Jwt jwt, UUID id) {
    UUID customer = customers.id(jwt, false);
    var rows =
        db.queryForList(
            "SELECT t.* FROM wallet_transactions t LEFT JOIN wallets w ON w.id=t.destination_wallet"
                + " WHERE t.id=? AND (t.customer_id=? OR w.customer_id=?)",
            id,
            customer,
            customer);
    if (rows.size() != 1) throw DomainFailure.denied();
    return rows.getFirst();
  }

  public List<Map<String, Object>> history(Jwt jwt, int page, int size, String status) {
    return history(jwt, page, size, status, null);
  }

  public List<Map<String, Object>> history(
      Jwt jwt, int page, int size, String status, String reference) {
    if (page < 0 || page > 10000 || size < 1 || size > 100)
      throw DomainFailure.conflict("INVALID_PAGE");
    UUID customer = customers.id(jwt, false);
    return db.queryForList(
        "SELECT t.id,t.reference,t.kind,t.status,t.amount AS"
            + " amount_minor,t.currency,t.source_wallet,t.destination_wallet,t.created_at FROM"
            + " wallet_transactions t LEFT JOIN wallets w ON w.id=t.destination_wallet WHERE"
            + " (t.customer_id=? OR w.customer_id=?) AND (CAST(? AS varchar) IS NULL OR t.status=?)"
            + " AND (CAST(? AS varchar) IS NULL OR t.reference=?) ORDER BY t.created_at DESC,t.id"
            + " DESC LIMIT ? OFFSET ?",
        customer,
        customer,
        status,
        status,
        reference,
        reference,
        size,
        (long) page * size);
  }

  @Transactional
  public Map<String, Object> merchant(Jwt jwt) {
    UUID customer = customers.id(jwt, true),
        wallet = (UUID) customers.wallets(jwt).getFirst().get("id");
    db.update(
        "INSERT INTO merchant_wallets(merchant_id,customer_id,wallet_id,status)"
            + " VALUES(?,?,?,'ACTIVE') ON CONFLICT(customer_id) DO NOTHING",
        UUID.randomUUID(),
        customer,
        wallet);
    return db.queryForMap("SELECT * FROM merchant_wallets WHERE customer_id=?", customer);
  }
}
