package com.innocodes.payflow.wallet.outbox;

import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "payflow.outbox.enabled", havingValue = "true")
public class WalletOutboxPublisher {
  final JdbcTemplate db;
  final KafkaTemplate<String, String> kafka;
  final TransactionTemplate tx;

  public WalletOutboxPublisher(
      JdbcTemplate db, KafkaTemplate<String, String> kafka, PlatformTransactionManager manager) {
    this.db = db;
    this.kafka = kafka;
    this.tx = new TransactionTemplate(manager);
  }

  @Scheduled(fixedDelayString = "${payflow.outbox.interval-ms:1000}")
  public void publish() {
    tx.executeWithoutResult(
        s -> {
          var rows =
              db.queryForList(
                  "SELECT o.* FROM wallet_outbox o WHERE o.published_at IS NULL AND"
                      + " o.next_attempt_at<=now() AND NOT EXISTS(SELECT 1 FROM wallet_outbox older"
                      + " WHERE older.aggregate_id=o.aggregate_id AND older.published_at IS NULL"
                      + " AND older.sequence<o.sequence) ORDER BY o.sequence LIMIT 20 FOR UPDATE OF"
                      + " o SKIP LOCKED");
          for (var row : rows)
            try {
              kafka
                  .send(
                      "payflow.wallet.events.v1",
                      row.get("aggregate_id").toString(),
                      (String) row.get("payload"))
                  .get(4, TimeUnit.SECONDS);
              db.update(
                  "UPDATE wallet_outbox SET published_at=now(),attempts=attempts+1 WHERE id=?",
                  row.get("id"));
            } catch (Exception e) {
              if (e instanceof InterruptedException) Thread.currentThread().interrupt();
              db.update(
                  "UPDATE wallet_outbox SET attempts=attempts+1,next_attempt_at=now()+interval '30"
                      + " seconds' WHERE id=?",
                  row.get("id"));
            }
        });
  }
}
