# 09 — Kafka, event contracts, outboxes, Processor, and recovery

## What and why

HTTP accepts a payment before asynchronous authorization/accounting finish. Kafka decouples producers from independent downstream consumers and absorbs temporary processing delay. The tradeoff is eventual consistency, ordering boundaries, retained data, duplicate delivery, and explicit operational recovery. A broker is not a global database transaction coordinator.

## Shared contracts and topic topology


Source: [shared/event-contracts/src/main/java/com/innocodes/payflow/contracts/payment/PaymentInitiatedEvent.java](../../shared/event-contracts/src/main/java/com/innocodes/payflow/contracts/payment/PaymentInitiatedEvent.java) (lines 7–17; excerpt).

<!-- excerpt: shared/event-contracts/src/main/java/com/innocodes/payflow/contracts/payment/PaymentInitiatedEvent.java:7:17 -->
```java
public record PaymentInitiatedEvent(
        UUID eventId,
        UUID paymentId,
        String merchantId,
        String reference,
        BigDecimal amount,
        String currency,
        String description,
        Instant occurredAt
) {
}
```


Source: [shared/event-contracts/src/main/java/com/innocodes/payflow/contracts/payment/PaymentProcessedEvent.java](../../shared/event-contracts/src/main/java/com/innocodes/payflow/contracts/payment/PaymentProcessedEvent.java) (lines 7–18; excerpt).

<!-- excerpt: shared/event-contracts/src/main/java/com/innocodes/payflow/contracts/payment/PaymentProcessedEvent.java:7:18 -->
```java
public record PaymentProcessedEvent(
        UUID eventId,
        UUID paymentId,
        String merchantId,
        String reference,
        BigDecimal amount,
        String currency,
        String status,
        String failureReason,
        Instant processedAt
) {
}
```


| Topic | Producer | Consumers / groups |
| --- | --- | --- |
| `payment-events` | Payment outbox | Processor / `transaction-processor-group` |
| `payment-processed` | Processor outbox | Payment / `payment-service-group`; Ledger / `ledger-service-group`; Notification / `notification-service-group` |
| `merchant-webhook-config` | Merchant outbox/snapshots | Notification config projection; independent of payment result topic |
| `payment-events-dlt` | Processor error recoverer | Operational recovery; not automatic redrive |
| `payment-processed-ledger-dlt` | Ledger recoverer | Ledger-specific recovery |
| `payment-processed-notification-dlt` | Notification recoverer | Notification-specific recovery |
| `merchant-webhook-config-notification-dlt` | Notification config recoverer | Config recovery |

Local payment topics have three partitions and replication factor one. Kafka keys are payment UUID strings; ordering is per partition, not across topics. Independent groups each receive the result stream; adding a Ledger consumer does not consume Payment's copy. More members in one group divide partitions; this says nothing about a separate DB polling scheduler's concurrency safety.

## Publication and crash windows


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/service/OutboxEventPublisher.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/service/OutboxEventPublisher.java) (lines 86–95; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/service/OutboxEventPublisher.java:86:95 -->
```java
        // Wait for Kafka to acknowledge the message.
        kafkaTemplate.send(record).get(
                SEND_TIMEOUT_SECONDS,
                TimeUnit.SECONDS
        );

        // Only mark as published after successful acknowledgement.
        event.markAsPublished();
        outboxEventRepository.save(event);
    }
```


The scheduler selects up to 100 PENDING rows, sends, waits for broker acknowledgement, then saves PUBLISHED. Failure leaves rows pending for another poll. Crash after Kafka acknowledgement but before the database update republishes the same event. `acks=all` and producer idempotence improve producer retry behavior; they do not provide an exactly-once transaction between DB and broker or deduplicate two independent publishers.


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/repository/OutboxEventRepository.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/repository/OutboxEventRepository.java) (lines 10–15; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/repository/OutboxEventRepository.java:10:15 -->
```java
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    List<OutboxEvent> findTop100ByStatusOrderByCreatedAtAsc(
            OutboxEventStatus status
    );
}
```


Processor's repository/publisher uses the same unclaimed polling approach. Neither has a lease, claim token, SKIP LOCKED, distributed lock, or optimistic version protecting the entire read/send sequence. Two replicas can both select and publish the same pending row. **One active Payment publisher and one active Processor publisher only**, including host processes and rolling-update overlap. Use a non-overlapping future handover/update policy. This is known technical debt, not fixed by containerization.

By contrast Merchant's config outbox and Notification's delivery store do use leases/fenced claims; do not generalize one implementation's safety to all outboxes. Publisher refactoring requires separate concurrency/crash tests and review.

## Processor execution

`PaymentInitiatedConsumer.consume()` parses the event, invokes `PaymentProcessingService.process()`, and acknowledges after the transactional service returns. The service checks processed event/payment identity, invokes the simulator, saves `processed_payments` and result `outbox_events` together. A new result event UUID is generated in the payload.


Source: [services/transaction-processor/src/main/java/com/innocodes/payflow/processor/service/AuthorizationSimulator.java](../../services/transaction-processor/src/main/java/com/innocodes/payflow/processor/service/AuthorizationSimulator.java) (lines 13–21; excerpt).

<!-- excerpt: services/transaction-processor/src/main/java/com/innocodes/payflow/processor/service/AuthorizationSimulator.java:13:21 -->
```java
    public AuthorizationResult authorize(String reference) {

        if (reference.toUpperCase(Locale.ROOT).contains(DECLINE_KEYWORD)) {
            return new AuthorizationResult(false, FAILURE_REASON);
        }

        return new AuthorizationResult(true, null);
    }

```


Normal references approve; a case-insensitive DECLINE substring rejects with SIMULATED_DECLINE. This is an existing deterministic development mechanism, not a real bank/card gateway. Processor has no HTTP server or dedicated tests in the focused reactor; its behavior is exercised by the opt-in lifecycle suite.

**Identity nuance:** Processor outbox row UUID/header can differ from the `PaymentProcessedEvent.eventId` inside JSON. Consumers correlate/deduplicate business events using the payload event ID, not an arbitrary transport header.

## Consumer commit and error recovery

A DB commit followed by acknowledgement has a crash gap; Kafka may redeliver after DB success. Durable receipts and uniqueness checks must therefore make equivalent repeats safe and reject conflicting payloads. Ledger compares the full canonical result and journal operation, not merely count rows.


Source: [services/transaction-processor/src/main/java/com/innocodes/payflow/processor/config/KafkaConsumerConfig.java](../../services/transaction-processor/src/main/java/com/innocodes/payflow/processor/config/KafkaConsumerConfig.java) (lines 30–39; excerpt).

<!-- excerpt: services/transaction-processor/src/main/java/com/innocodes/payflow/processor/config/KafkaConsumerConfig.java:30:39 -->
```java
        recoverer.setFailIfSendResultIsError(true);

        DefaultErrorHandler errorHandler = new DefaultErrorHandler(
                recoverer,
                new FixedBackOff(1_000L, 3L)
        );

        errorHandler.setCommitRecovered(true);

        return errorHandler;
```


Processor uses three retries one second apart, then its DLT with recovery commit. Ledger/Notification additionally classify malformed or conflicting events as permanent failures, use independent DLTs, and require successful DLT publication before recovery commit. Payment result handling uses its own listener configuration; do not attribute Ledger's error handler to it. DLT publication itself may duplicate across a crash; DLT is not a completed redrive workflow.

## Safe inspection and evidence

```sh
docker exec payflow-kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe \
  --group transaction-processor-group --group payment-service-group --group ledger-service-group
```

Read-only historical inspection uses **manual partition assignment** and `enable.auto.commit=false`; never join/reset an application's group to inspect data. Current-offset is the next offset to consume. Zero lag means a group advanced, not independently that a journal or webhook exists; corroborate durable receipts. Concrete commands/offsets are in [live trace](12-gateway-testing-and-postman.md).

## Lessons and limits

The outbox closes the 'DB committed, publication intent lost' gap but retains at-least-once delivery. Consumer idempotency and HTTP idempotency solve different duplicate sources. Partition count does not authorize multi-replica publishers. Kafka currently advertises localhost externally and stores active logs outside its named mount; migration must preserve the existing broker/container and solve network metadata safely. See [Kubernetes](13-kubernetes-preparation.md).
