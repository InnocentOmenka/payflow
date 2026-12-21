package com.innocodes.payflow.wallet.paystack.infrastructure;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;
import com.innocodes.payflow.wallet.paystack.PaystackProvider;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Explicit local provider simulator with durable test state; never a substitute for real
 * verification.
 */
@Component
@ConditionalOnProperty(name = "payflow.provider.mode", havingValue = "fake", matchIfMissing = true)
public class FakePaystack implements PaystackProvider {
  private final JdbcTemplate db;

  public FakePaystack(JdbcTemplate db) {
    this.db = db;
  }

  public Initialized initialize(String ref, long minor, String email) {
    db.update(
        "INSERT INTO fake_provider_transactions(reference,amount,email,status)"
            + " VALUES(?,?,?,'pending') ON CONFLICT DO NOTHING",
        ref,
        minor,
        email);
    return new Initialized(ref, "http://localhost:8087/simulator/" + ref, true);
  }

  public Result verify(String ref) {
    var rows = db.queryForList("SELECT * FROM fake_provider_transactions WHERE reference=?", ref);
    if (rows.size() != 1) throw DomainFailure.conflict("FAKE_PROVIDER_STATE_MISSING");
    var row = rows.getFirst();
    return new Result(
        ref,
        ((Number) row.get("amount")).longValue(),
        "NGN",
        (String) row.get("status"),
        "FAKE",
        (String) row.get("email"),
        "fake-" + ref,
        true);
  }

  /**
   * Simulated name enquiry for local testing. Numbers starting 000 are "no such account"; any
   * other number returns a clearly simulated name, never a real person's.
   */
  @Override
  public BankAccount resolveAccount(String account, String bank) {
    if (!account.matches("[0-9]{10}") || !bank.matches("[0-9]{3,6}"))
      throw DomainFailure.conflict("INVALID_BANK_ACCOUNT");
    if (account.startsWith("000")) throw DomainFailure.denied();
    return new BankAccount(account, bank, "SIMULATED ACCOUNT " + account.substring(6), true);
  }

  public void settle(String ref, boolean successful) {
    if (db.update(
            "UPDATE fake_provider_transactions SET status=? WHERE reference=?",
            successful ? "success" : "failed",
            ref)
        != 1) throw DomainFailure.denied();
  }

  void store(Result result) {
    db.update(
        "UPDATE fake_provider_transactions SET amount=?,email=?,status=? WHERE reference=?",
        result.amountMinor(),
        result.email(),
        result.status(),
        result.reference());
  }

  void clear() {
    db.update("DELETE FROM fake_provider_transactions");
  }

  public boolean simulated() {
    return true;
  }
}
