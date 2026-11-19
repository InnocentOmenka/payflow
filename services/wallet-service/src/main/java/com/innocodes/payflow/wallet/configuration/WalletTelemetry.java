package com.innocodes.payflow.wallet.configuration;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Bounded aggregate gauges: no customer, reference, token or email labels. */
@Component
public class WalletTelemetry {
  private final JdbcTemplate db;

  public WalletTelemetry(JdbcTemplate db, MeterRegistry metrics) {
    this.db = db;
    Gauge.builder(
            "payflow.wallet.outbox.pending",
            this,
            t -> t.scalar("SELECT count(*) FROM wallet_outbox WHERE published_at IS NULL"))
        .register(metrics);
    Gauge.builder(
            "payflow.wallet.reconciliation.mismatches",
            this,
            t ->
                t.scalar(
                    "SELECT count(*) FROM (SELECT a.id FROM accounts a LEFT JOIN postings p ON"
                        + " p.account_id=a.id GROUP BY a.id HAVING a.balance<>COALESCE(sum(CASE"
                        + " WHEN p.side=a.normal_side THEN p.amount ELSE -p.amount END),0))"
                        + " mismatches"))
        .register(metrics);
    Gauge.builder(
            "payflow.wallet.funding.unresolved",
            this,
            t ->
                t.scalar(
                    "SELECT count(*) FROM wallet_transactions WHERE kind='FUNDING' AND status IN"
                        + " ('PENDING','UNKNOWN')"))
        .register(metrics);
  }

  private double scalar(String sql) {
    try {
      return db.queryForObject(sql, Long.class).doubleValue();
    } catch (RuntimeException unavailable) {
      return Double.NaN;
    }
  }
}
