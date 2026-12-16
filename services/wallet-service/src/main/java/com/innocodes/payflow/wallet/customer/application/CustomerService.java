package com.innocodes.payflow.wallet.customer.application;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CustomerService {
  final JdbcTemplate db;

  public CustomerService(JdbcTemplate db) {
    this.db = db;
  }

  @Transactional
  public Map<String, Object> register(Jwt jwt, String name, String email) {
    UUID id = UUID.randomUUID();
    db.update(
        "INSERT INTO customers(id,issuer,subject,display_name,email,status)"
            + " VALUES(?,?,?,?,?,'ACTIVE') ON CONFLICT(issuer,subject) DO NOTHING",
        id,
        jwt.getIssuer().toString(),
        jwt.getSubject(),
        name,
        email);
    UUID customer = id(jwt, false);
    UUID wallet = UUID.randomUUID();
    int created =
        db.update(
            "INSERT INTO wallets(id,customer_id,currency,status) VALUES(?,?,'NGN','ACTIVE') ON"
                + " CONFLICT(customer_id,currency) DO NOTHING",
            wallet,
            customer);
    if (created == 1)
      for (String bucket : List.of("AVAILABLE", "RESERVED", "PENDING"))
        db.update(
            "INSERT INTO accounts(id,wallet_id,bucket,normal_side) VALUES(?,?,?,'CREDIT')",
            UUID.randomUUID(),
            wallet,
            bucket);
    return profile(jwt);
  }

  public UUID id(Jwt jwt, boolean active) {
    var rows =
        db.queryForList(
            "SELECT id,status FROM customers WHERE issuer=? AND subject=?",
            jwt.getIssuer().toString(),
            jwt.getSubject());
    if (rows.size() != 1) throw DomainFailure.denied();
    if (active && !rows.getFirst().get("status").equals("ACTIVE"))
      throw DomainFailure.conflict("CUSTOMER_SUSPENDED");
    return (UUID) rows.getFirst().get("id");
  }

  public Map<String, Object> profile(Jwt jwt) {
    var rows = db.queryForList(
        "SELECT id,display_name,email,status,created_at,handle FROM customers WHERE issuer=? AND subject=?",
        jwt.getIssuer().toString(), jwt.getSubject());
    if (rows.isEmpty())
      throw new DomainFailure(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_REGISTERED");
    return rows.getFirst();
  }

  @Transactional
  public Map<String, Object> registerHandle(Jwt jwt, String handle) {
    UUID customer = id(jwt, true);
    String normalized = handle.toLowerCase(Locale.ROOT);
    var current = db.queryForMap("SELECT handle FROM customers WHERE id=? FOR UPDATE", customer).get("handle");
    if (current != null && !current.equals(normalized)) throw DomainFailure.conflict("HANDLE_ALREADY_SET");
    if (current == null) db.update("UPDATE customers SET handle=? WHERE id=?", normalized, customer);
    return Map.of("handle", normalized);
  }

  @Transactional(readOnly = true)
  public Map<String, Object> resolveRecipient(Jwt jwt, String handle) {
    UUID customer = id(jwt, true);
    var rows = db.queryForList(
        "SELECT c.handle,c.display_name,w.id AS destination_wallet FROM customers c JOIN wallets w"
            + " ON w.customer_id=c.id WHERE c.handle=? AND c.id<>? AND c.status='ACTIVE'"
            + " AND w.status='ACTIVE' AND w.currency='NGN'",
        handle.toLowerCase(Locale.ROOT), customer);
    if (rows.size() != 1) throw DomainFailure.denied();
    return rows.getFirst();
  }

  @Transactional
  public Map<String, Object> update(Jwt jwt, String name, String email) {
    db.update("UPDATE customers SET display_name=?,email=? WHERE id=?", name, email, id(jwt, true));
    return profile(jwt);
  }

  public Map<String, Object> wallet(Jwt jwt, UUID wallet) {
    UUID customer = id(jwt, false);
    var rows =
        db.queryForList(
            "SELECT w.id,w.currency,w.status,a.bucket,a.balance AS balance_minor FROM wallets w"
                + " JOIN accounts a ON a.wallet_id=w.id WHERE w.id=? AND w.customer_id=? ORDER BY"
                + " a.bucket",
            wallet,
            customer);
    if (rows.isEmpty()) throw DomainFailure.denied();
    return Map.of("walletId", wallet, "currency", "NGN", "buckets", rows);
  }

  public List<Map<String, Object>> wallets(Jwt jwt) {
    return db.queryForList(
        "SELECT id,currency,status FROM wallets WHERE customer_id=?", id(jwt, false));
  }

  @Transactional
  public void status(Jwt admin, UUID id, String status) {
    if (!Set.of("ACTIVE", "SUSPENDED").contains(status))
      throw DomainFailure.conflict("INVALID_STATUS");
    if (db.update("UPDATE customers SET status=? WHERE id=?", status, id) != 1)
      throw DomainFailure.denied();
    audit(admin.getSubject(), "CUSTOMER_" + status, id.toString());
  }

  @Transactional
  public void closeWallet(Jwt jwt, UUID wallet) {
    UUID customer = id(jwt, true);
    var rows =
        db.queryForList(
            "SELECT id FROM wallets WHERE id=? AND customer_id=? FOR UPDATE", wallet, customer);
    if (rows.size() != 1) throw DomainFailure.denied();
    if (db.queryForObject(
            "SELECT count(*) FROM wallet_transactions WHERE (source_wallet=? OR"
                + " destination_wallet=?) AND status IN ('PENDING','REVIEW','UNKNOWN')",
            Long.class,
            wallet,
            wallet)
        > 0) throw DomainFailure.conflict("WALLET_HAS_PENDING_TRANSACTIONS");
    var balances =
        db.queryForList(
            "SELECT balance FROM accounts WHERE wallet_id=? ORDER BY id FOR UPDATE",
            Long.class,
            wallet);
    if (balances.stream().anyMatch(b -> b != 0)) throw DomainFailure.conflict("WALLET_NOT_EMPTY");
    db.update("UPDATE wallets SET status='CLOSED' WHERE id=?", wallet);
    audit(jwt.getSubject(), "WALLET_CLOSED", wallet.toString());
  }

  /** Reopens a closed wallet after an authorized review, including a late payout reversal. */
  @Transactional
  public void reopenWallet(Jwt admin, UUID wallet) {
    var rows =
        db.queryForList(
            "SELECT w.status,c.status AS customer_status FROM wallets w JOIN customers c ON"
                + " c.id=w.customer_id WHERE w.id=? FOR UPDATE OF c,w",
            wallet);
    if (rows.size() != 1) throw DomainFailure.denied();
    if (!"ACTIVE".equals(rows.getFirst().get("customer_status")))
      throw DomainFailure.conflict("CUSTOMER_SUSPENDED");
    if ("ACTIVE".equals(rows.getFirst().get("status"))) return;
    db.update("UPDATE wallets SET status='ACTIVE' WHERE id=?", wallet);
    audit(admin.getSubject(), "WALLET_REOPENED", wallet.toString());
  }

  public void audit(String actor, String action, String target) {
    db.update(
        "INSERT INTO audit_events(id,actor,action,target) VALUES(?,?,?,?)",
        UUID.randomUUID(),
        actor,
        action,
        target);
  }
}
