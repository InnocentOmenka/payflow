package com.innocodes.payflow.wallet.guardian.application;

import com.innocodes.payflow.wallet.shared.domain.DomainFailure;

import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.HexFormat;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class Guardian {
  final JdbcTemplate db;
  final JdbcTemplate audit;
  final StringRedisTemplate redis;
  final TransactionTemplate durable;
  final MeterRegistry metrics;
  final boolean recovery;
  final int recoverySeconds;
  static final DefaultRedisScript<Long> VELOCITY =
      new DefaultRedisScript<>(
          com.innocodes.payflow.traffic.RedisRecovery.lua(2, 3, "-1") + "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],ARGV[1])"
              + " end; return n",
          Long.class);

  public Guardian(
      JdbcTemplate db,
      StringRedisTemplate redis,
      @org.springframework.beans.factory.annotation.Qualifier("auditTransactionManager")
          PlatformTransactionManager tx,
      MeterRegistry metrics,
      @org.springframework.beans.factory.annotation.Qualifier("auditJdbc") JdbcTemplate audit) {
    this(db, redis, tx, metrics, audit, false, 3600);
  }

  @org.springframework.beans.factory.annotation.Autowired
  public Guardian(JdbcTemplate db, StringRedisTemplate redis,
      @org.springframework.beans.factory.annotation.Qualifier("auditTransactionManager") PlatformTransactionManager tx,
      MeterRegistry metrics, @org.springframework.beans.factory.annotation.Qualifier("auditJdbc") JdbcTemplate audit,
      @org.springframework.beans.factory.annotation.Value("${payflow.redis.recovery-required:false}") boolean recovery,
      @org.springframework.beans.factory.annotation.Value("${payflow.redis.recovery-seconds:3600}") int recoverySeconds) {
    if (recovery && recoverySeconds < 3600) throw new IllegalArgumentException("Recovery window must cover Guardian velocity windows");
    this.recovery = recovery;
    this.recoverySeconds = recoverySeconds;
    this.db = db;
    this.audit = audit;
    this.redis = redis;
    this.metrics = metrics;
    durable = new TransactionTemplate(tx);
    durable.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  public record Decision(String decision, int score, List<String> reasons, int version) {}

  public Decision assess(UUID customer, String reference, long amount) {
    var rule =
        db.queryForMap(
            "SELECT * FROM risk_rules WHERE customer_id IS NULL OR customer_id=? ORDER BY"
                + " (customer_id IS NOT NULL) DESC,version DESC LIMIT 1",
            customer);
    var reasons = new ArrayList<String>();
    int score = 0;
    if (!(Boolean) rule.get("enabled")) {
      reasons.add("RULES_DISABLED_REVIEW");
      score = 50;
    }
    if (amount > ((Number) rule.get("max_amount")).longValue()) {
      score = 100;
      reasons.add("AMOUNT_LIMIT");
    } else if (amount > ((Number) rule.get("review_amount")).longValue()) {
      score = Math.max(score, 50);
      reasons.add("HIGH_AMOUNT");
    }
    try {
      Long velocity =
          redis.execute(
              VELOCITY,
              List.of("payflow:v1:velocity:" + customer + ":" + rule.get("version")),
              String.valueOf(rule.get("window_seconds")), String.valueOf(recovery), String.valueOf(recoverySeconds));
      if (velocity == null) throw new IllegalStateException();
      if (velocity < 0) {
        score = Math.max(score, 50);
        reasons.add("REDIS_RECOVERING");
      }
      if (velocity > ((Number) rule.get("max_per_minute")).longValue()) {
        score = 100;
        reasons.add("VELOCITY_LIMIT");
      }
    } catch (RuntimeException unavailable) {
      score = Math.max(score, 50);
      reasons.add("VELOCITY_UNAVAILABLE");
    }
    long failures =
        db.queryForObject(
            "SELECT count(*) FROM wallet_transactions WHERE customer_id=? AND status='FAILED' AND"
                + " created_at>now()-interval '1 hour'",
            Long.class,
            customer);
    if (failures >= 3) {
      score = Math.max(score, 50);
      reasons.add("REPEATED_FAILURES");
    }
    long attempts =
        db.queryForObject(
            "SELECT count(*) FROM risk_decisions WHERE customer_id=? AND reference=? AND"
                + " created_at>now()-interval '10 minutes'",
            Long.class,
            customer,
            reference);
    if (attempts >= 3) {
      score = Math.max(score, 50);
      reasons.add("SUSPICIOUS_RETRY");
    }
    var average =
        db.queryForObject(
            "SELECT COALESCE(avg(amount),0) FROM wallet_transactions WHERE customer_id=? AND"
                + " status='SUCCESSFUL' AND created_at>now()-interval '30 days'",
            java.math.BigDecimal.class,
            customer);
    if (average != null
        && average.signum() > 0
        && java.math.BigDecimal.valueOf(amount)
                .compareTo(average.multiply(java.math.BigDecimal.TEN))
            > 0) {
      score = Math.max(score, 50);
      reasons.add("UNUSUAL_AMOUNT");
    }
    var decision =
        new Decision(
            score >= 100 ? "BLOCK" : score >= 50 ? "REVIEW" : "ALLOW",
            score,
            List.copyOf(reasons),
            ((Number) rule.get("version")).intValue());
    UUID decisionId = UUID.randomUUID();
    durable.executeWithoutResult(
        s -> {
          audit.update(
              "INSERT INTO"
                  + " risk_decisions(id,customer_id,reference,rule_version,decision,score,reasons)"
                  + " VALUES(?,?,?,?,?,?,?)",
              decisionId,
              customer,
              reference,
              decision.version(),
              decision.decision(),
              decision.score(),
              String.join(",", reasons));
          audit.update(
              "INSERT INTO wallet_outbox(id,aggregate_id,event_type,payload) VALUES(?,?,?,?)",
              UUID.randomUUID(),
              customer,
              "RiskDecision",
              tools.jackson.databind.json.JsonMapper.builder()
                  .build()
                  .writeValueAsString(
                      Map.of(
                          "schemaVersion",
                          1,
                          "eventId",
                          UUID.randomUUID(),
                          "type",
                          "RiskDecision",
                          "decisionId",
                          decisionId,
                          "occurredAt",
                          java.time.Instant.now().toString(),
                          "correlationId",
                          Objects.toString(org.slf4j.MDC.get("correlationId"), ""),
                          "traceId",
                          Objects.toString(org.slf4j.MDC.get("traceId"), ""),
                          "decision",
                          decision.decision(),
                          "ruleVersion",
                          decision.version(),
                          "reasonCodes",
                          decision.reasons())));
        });
    metrics.counter("payflow.risk.decisions", "decision", decision.decision()).increment();
    return decision;
  }

  @org.springframework.transaction.annotation.Transactional
  public int newRule(
      String actor, UUID customer, long maximum, long review, int frequency, int seconds) {
    if (maximum < 1
        || review < 1
        || review > maximum
        || frequency < 1
        || frequency > 1000
        || seconds < 1
        || seconds > 3600) throw DomainFailure.conflict("INVALID_RULE");
    db.queryForList("SELECT pg_advisory_xact_lock(873445001)");
    int version = db.queryForObject("SELECT max(version)+1 FROM risk_rules", Integer.class);
    db.update(
        "INSERT INTO"
            + " risk_rules(version,max_amount,review_amount,max_per_minute,enabled,customer_id,window_seconds)"
            + " VALUES(?,?,?,?,true,?,?)",
        version,
        maximum,
        review,
        frequency,
        customer,
        seconds);
    db.update(
        "INSERT INTO audit_events(id,actor,action,target) VALUES(?,?,'RISK_RULE_CREATED',?)",
        UUID.randomUUID(),
        actor,
        String.valueOf(version));
    return version;
  }

  public static String hash(String value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
