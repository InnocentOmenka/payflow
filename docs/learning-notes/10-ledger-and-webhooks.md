# 10 — Ledger accounting and durable signed webhooks

## What and why

A payment status is an operational outcome; a journal records balanced accounting effects. A webhook tells a merchant about that outcome through an independently failing network. These are separate consumers of the same result event, not one synchronous request chain or one distributed transaction.

Ledger and webhook implementations are committed and tested. Notification is **deferred in the current local runtime**, not absent from source and not part of the five-image milestone.

## Ledger execution and invariants

`PaymentProcessedConsumer.consume()` deserializes `PaymentProcessedEvent`, calls transactional `PaymentProcessedService.process()`, and acknowledges only after commit. The service validates identity/amount/status, accepts equivalent replay, rejects conflicts by event/payment, persists its result receipt, and posts a success journal in the same database transaction.


Source: [services/ledger-service/src/main/java/com/innocodes/payflow/ledger/service/PaymentProcessedService.java](../../services/ledger-service/src/main/java/com/innocodes/payflow/ledger/service/PaymentProcessedService.java) (lines 59–70; excerpt).

<!-- excerpt: services/ledger-service/src/main/java/com/innocodes/payflow/ledger/service/PaymentProcessedService.java:59:70 -->
```java
        if ("SUCCESSFUL".equals(event.status())) {
            journalPostingService.postJournal(
                    event.paymentId(), event.eventId(), event.merchantId(), event.reference(),
                    JournalType.PAYMENT_CAPTURE, event.currency(), "Successful payment capture",
                    List.of(
                            new JournalEntryRequest("1001", EntryType.DEBIT, event.amount()),
                            new JournalEntryRequest("2001", EntryType.CREDIT, event.amount())
                    )
            );
        }
    }

```


A FAILED event still gets a durable receipt but no PAYMENT_CAPTURE journal. This matters for tests: 'no journal' before consumption is not evidence of correct decline handling; wait for the receipt.


Source: [services/ledger-service/src/main/java/com/innocodes/payflow/ledger/service/JournalPostingService.java](../../services/ledger-service/src/main/java/com/innocodes/payflow/ledger/service/JournalPostingService.java) (lines 211–219; excerpt).

<!-- excerpt: services/ledger-service/src/main/java/com/innocodes/payflow/ledger/service/JournalPostingService.java:211:219 -->
```java
        if (totalDebits.compareTo(totalCredits) != 0) {
            throw new IllegalArgumentException(
                    "Journal is not balanced. Total debits: "
                            + totalDebits
                            + ", total credits: "
                            + totalCredits
            );
        }
    }
```


`JournalPostingService.validateEntries()` requires at least two positive valid entries, both sides, amount scale <= 2 and NUMERIC(19,2) range. `postJournal()` checks account existence/activity/currency and compares any existing payment/type operation with its original source event, metadata and normalized lines. The transaction writes header and lines together. Database uniqueness protects payment/type and event identity.

For NGN 10, account 1001 Payment Provider Clearing is debited 10 and account 2001 Merchant Payable credited 10. Equal totals are necessary but not by themselves proof the correct accounts were chosen; tests and metadata checks cover that too. This is the modeled capture posting, not external bank settlement/reconciliation.

Tables: `ledger_accounts`, `journals`, `journal_lines`, `processed_payment_events`; actual changelogs are under Ledger `src/main/resources/db/changelog/changes/`. Ledger 81 tests passed in the containerization reactor, including balancing, replay/conflict, PostgreSQL transactions and real Kafka recovery. The live trace found one POSTED journal and two balanced lines.

## Notification ingestion, claims and delivery

`PaymentProcessedConsumer` invokes `NotificationIngestionService.process()` (see actual service method below) before acknowledgement; canonical event and immutable JSON body are stored in `notifications`. `event_id` is primary identity and payment_id unique. Matching replay does not reset delivery attempts/state/body. `notification_attempts` persists dispatch outcomes.


Source: [services/notification-service/src/main/java/com/innocodes/payflow/notification/service/NotificationIngestionService.java](../../services/notification-service/src/main/java/com/innocodes/payflow/notification/service/NotificationIngestionService.java) (lines 24–33; excerpt).

<!-- excerpt: services/notification-service/src/main/java/com/innocodes/payflow/notification/service/NotificationIngestionService.java:24:33 -->
```java
    public void process(PaymentProcessedEvent event) {
        validate(event);
        // Canonical values make equivalent numeric scales and sub-microsecond timestamps replay safely.
        var canonical = new PaymentProcessedEvent(event.eventId(), event.paymentId(), event.merchantId(),
                event.reference(), event.amount().setScale(2), event.currency(), event.status(),
                event.failureReason(), event.processedAt().truncatedTo(ChronoUnit.MICROS));
        String payload = mapper.writeValueAsString(canonical);
        var existing = repository.findById(event.eventId());
        if (existing.isPresent()) {
            if (existing.get().eventPayload().equals(payload)) {
```


`DeliveryWorker` claims a due notification through `DeliveryStore.claim()`, performs HTTP outside the claim transaction, then calls `DeliveryStore.complete()` in a new transaction. Claims use a token/lease and PostgreSQL locking:


Source: [services/notification-service/src/main/java/com/innocodes/payflow/notification/service/DeliveryStore.java](../../services/notification-service/src/main/java/com/innocodes/payflow/notification/service/DeliveryStore.java) (lines 31–40; excerpt).

<!-- excerpt: services/notification-service/src/main/java/com/innocodes/payflow/notification/service/DeliveryStore.java:31:40 -->
```java
    public Optional<Notification> claim() {
        var due = jdbc.query("""
                SELECT * FROM notifications
                WHERE (delivery_state = 'PENDING' AND next_attempt_at <= clock_timestamp())
                   OR (delivery_state = 'IN_FLIGHT' AND lease_until <= clock_timestamp())
                ORDER BY next_attempt_at, event_id
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, NotificationRepository.MAPPER);
        if (due.isEmpty()) {
            return Optional.empty();
```


Expired claims mark their prior attempt LEASE_EXPIRED and count against the attempt limit. Completion verifies the current unexpired token, preventing stale workers from overwriting newer state. Fencing protects DB state, not duplicate external side effects: a receiver may accept before the sender crashes. Merchant receivers must durably deduplicate eventId.

## Signature and outbound security


Source: [services/notification-service/src/main/java/com/innocodes/payflow/notification/delivery/WebhookSigner.java](../../services/notification-service/src/main/java/com/innocodes/payflow/notification/delivery/WebhookSigner.java) (lines 12–21; excerpt).

<!-- excerpt: services/notification-service/src/main/java/com/innocodes/payflow/notification/delivery/WebhookSigner.java:12:21 -->
```java
    public static String sign(String secret, String timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "v1=" + HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC signing unavailable", exception);
        }
    }
}
```


Signature is `v1=` + hex HMAC-SHA256 over delivery timestamp + dot + exact UTF-8 persisted body. Receivers validate freshness, compare signature in constant time over original bytes, and deduplicate event identity before effects. Do not sign reserialized/reformatted JSON.

Headers include PayFlow-Webhook-Id, Timestamp, Signature, plus key/config-version context in the HTTP client. Defaults: eight attempts; jittered exponential retry; 2xx delivered; 408/429/5xx retry; redirects/other 4xx terminal; no automatic HTTP redirect/retry. HTTPS/443 and validated/pinned DNS block SSRF, private/loopback/metadata destinations. Only the explicit development profile/local flag permits loopback test receivers; it is not a production bypass.

## Merchant-owned webhook configuration and secret lifecycle

`WebhookConfigurationService` owns merchant destination/enabled/key reference/config version. `WebhookSecretService.provision()` provisions a reference/version using shared SecretWriter; secret material is not a Kafka event or ordinary configuration response. `LocalEncryptedFileSecrets` is a development adapter, not a production secret manager. `MerchantOutboxPublisher` publishes leased outbox events and periodic snapshots to compacted `merchant-webhook-config`.

Notification's `MerchantConfigurationConsumer` and `MerchantProjectionService` update `merchant_webhook_projection` and `merchant_configuration_receipts`. `ProjectedMerchantDestinationResolver.resolve()` requires enabled ACTIVE configuration, fresh confirmation and an available referenced key; same-version snapshots support restart recovery. Two-phase rotation means provisioning/distributing a new key precedes activating its configuration; receiver overlap must be coordinated. Versions cannot be silently rolled back. The old static destination map is not a production override.

Detailed historical configuration/rotation evidence: [services/merchant-service/WEBHOOKS.md](../../services/merchant-service/WEBHOOKS.md), [services/merchant-service/CHECKPOINT-2-VALIDATION.md](../../services/merchant-service/CHECKPOINT-2-VALIDATION.md), [services/notification-service/README.md](../../services/notification-service/README.md). These guides are scoped to their milestone, not permission to run setup/migration commands now. Current security denies webhook-management HTTP routes; internal service fixtures can still exercise implementation.

## Testing and current limits

```sh
mvn -pl services/ledger-service -am test
mvn -pl services/notification-service -am test
```

These existing commands use disposable infrastructure; not rerun for documentation. Notification service guide/earlier milestone records report 85 tests within broader runs. The opt-in lifecycle suite proves a signed success and failure webhook with an independent receiver in fresh infrastructure; it does not prove local production-style webhook configuration.

Local Notification was stopped with migration 002 unapplied; no webhook was configured during the live Gateway exercise. No Notification image exists in this milestone. Redrive/admin APIs, retention, production key management and operational alerting remain incomplete. Do not start/migrate Notification automatically to make a diagram look complete.
