package com.innocodes.payflow.wallet.ledger.application;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** All balance mutations and immutable double-entry postings share ONE PostgreSQL transaction. */
@Service
public class WalletAccounting {
  public static final UUID CLEARING = UUID.fromString("00000000-0000-0000-0000-000000000001");
  final JdbcTemplate db;

  public WalletAccounting(JdbcTemplate db) {
    this.db = db;
  }

  public UUID account(UUID wallet, String bucket) {
    return db.queryForObject(
        "SELECT id FROM accounts WHERE wallet_id=? AND bucket=?", UUID.class, wallet, bucket);
  }

  public void requireOwner(UUID customer, UUID wallet) {
    // Locks account status to serialize suspension with financial operations.
    var rows =
        db.queryForList(
            "SELECT c.id FROM customers c JOIN wallets w ON w.customer_id=c.id WHERE w.id=? AND"
                + " c.id=? AND c.status='ACTIVE' AND w.status='ACTIVE' FOR SHARE OF c,w",
            wallet,
            customer);
    if (rows.size() != 1) throw DomainFailure.denied();
  }

  public void requireDestination(UUID wallet) {
    if (db.queryForList(
                "SELECT c.id FROM customers c JOIN wallets w ON w.customer_id=c.id WHERE w.id=? AND"
                    + " c.status='ACTIVE' AND w.status='ACTIVE' FOR SHARE OF c,w",
                wallet)
            .size()
        != 1) throw DomainFailure.denied();
  }

  public void post(UUID transaction, String phase, UUID debit, UUID credit, long amount) {
    if (debit.equals(credit) || amount <= 0) throw DomainFailure.conflict("INVALID_POSTING");
    // Deterministic database lock ordering; serializes competing spends.
    var ids = new ArrayList<>(List.of(debit, credit));
    ids.sort(Comparator.naturalOrder());
    var state = new HashMap<UUID, Map<String, Object>>();
    for (UUID id : ids)
      state.put(id, db.queryForMap("SELECT * FROM accounts WHERE id=? FOR UPDATE", id));
    UUID journal = UUID.randomUUID();
    db.update(
        "INSERT INTO journals(id,transaction_id,phase) VALUES(?,?,?)", journal, transaction, phase);
    for (var leg : List.of(Map.entry(debit, "DEBIT"), Map.entry(credit, "CREDIT"))) {
      var a = state.get(leg.getKey());
      long sign = a.get("normal_side").equals(leg.getValue()) ? 1 : -1;
      long updated =
          Math.addExact(((Number) a.get("balance")).longValue(), Math.multiplyExact(sign, amount));
      if (updated < 0 && !(Boolean) a.get("allow_negative"))
        throw DomainFailure.conflict("INSUFFICIENT_FUNDS");
      db.update("UPDATE accounts SET balance=? WHERE id=?", updated, leg.getKey());
      db.update(
          "INSERT INTO postings(id,journal_id,account_id,side,amount) VALUES(?,?,?,?,?)",
          UUID.randomUUID(),
          journal,
          leg.getKey(),
          leg.getValue(),
          amount);
    }
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> reconcile() {
    return db.queryForList(
        "SELECT a.id,a.balance,COALESCE(sum(CASE WHEN p.side=a.normal_side THEN p.amount ELSE"
            + " -p.amount END),0) AS ledger_balance FROM accounts a LEFT JOIN postings p ON"
            + " p.account_id=a.id GROUP BY a.id HAVING a.balance<>COALESCE(sum(CASE WHEN"
            + " p.side=a.normal_side THEN p.amount ELSE -p.amount END),0)");
  }
}
