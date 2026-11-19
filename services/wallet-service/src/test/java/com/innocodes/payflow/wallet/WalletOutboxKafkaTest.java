package com.innocodes.payflow.wallet;

import com.innocodes.payflow.wallet.outbox.WalletOutboxPublisher;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.kafka.core.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.kafka.KafkaContainer;

@Testcontainers
class WalletOutboxKafkaTest {
  @Container static PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:17");
  @Container static KafkaContainer broker = new KafkaContainer("apache/kafka:4.1.2");

  @Test
  void orderedOutboxPublishesAcrossDatabaseTransactionsAndDoesNotRepublishConfirmedRows()
      throws Exception {
    var source = new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword());
    var jdbc = new JdbcTemplate(source);
    jdbc.execute(Files.readString(Path.of("src/main/resources/db/changelog/schema.sql")));
    try (var admin = Admin.create(Map.of("bootstrap.servers", broker.getBootstrapServers()))) {
      admin
          .createTopics(List.of(new NewTopic("payflow.wallet.events.v1", 1, (short) 1)))
          .all()
          .get();
    }
    UUID aggregate = UUID.randomUUID();
    for (int n = 1; n <= 2; n++)
      jdbc.update(
          "INSERT INTO wallet_outbox(id,aggregate_id,event_type,payload) VALUES(?,?,'fixture',?)",
          UUID.randomUUID(),
          aggregate,
          "{\"sequence\":" + n + "}");
    var factory =
        new DefaultKafkaProducerFactory<String, String>(
            Map.of(
                "bootstrap.servers",
                broker.getBootstrapServers(),
                "key.serializer",
                "org.apache.kafka.common.serialization.StringSerializer",
                "value.serializer",
                "org.apache.kafka.common.serialization.StringSerializer",
                "acks",
                "all"));
    var template = new KafkaTemplate<>(factory);
    try {
      var publisher = new WalletOutboxPublisher(jdbc, template, new JdbcTransactionManager(source));
      publisher.publish();
      assertEquals(
          1,
          jdbc.queryForObject(
              "SELECT count(*) FROM wallet_outbox WHERE published_at IS NOT NULL", Integer.class));
      publisher.publish();
      publisher.publish();
      assertEquals(
          2,
          jdbc.queryForObject(
              "SELECT count(*) FROM wallet_outbox WHERE published_at IS NOT NULL", Integer.class));
      try (var consumer =
          new KafkaConsumer<String, String>(
              Map.of(
                  "bootstrap.servers",
                  broker.getBootstrapServers(),
                  "group.id",
                  "fixture-" + UUID.randomUUID(),
                  "auto.offset.reset",
                  "earliest",
                  "enable.auto.commit",
                  "false"),
              new StringDeserializer(),
              new StringDeserializer())) {
        consumer.subscribe(List.of("payflow.wallet.events.v1"));
        var messages = new ArrayList<String>();
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (messages.size() < 2 && System.nanoTime() < deadline)
          consumer
              .poll(Duration.ofMillis(200))
              .forEach(
                  r -> {
                    assertEquals(aggregate.toString(), r.key());
                    messages.add(r.value());
                  });
        assertEquals(List.of("{\"sequence\":1}", "{\"sequence\":2}"), messages);
      }
    } finally {
      template.destroy();
      factory.destroy();
    }
  }
}
