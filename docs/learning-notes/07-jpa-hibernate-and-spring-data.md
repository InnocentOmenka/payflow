# 07 — JPA, Hibernate, repositories, locking, and dirty checking

## What and why

JPA (Jakarta Persistence) defines an object/persistence contract; Hibernate implements it; Spring Data JPA generates repository implementations. This lets domain services work with entities while PostgreSQL still enforces invariants. Notification intentionally uses JDBC for explicit claims/fenced updates; not every database access needs JPA.

## Actual mapping and repository


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/entity/Payment.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/entity/Payment.java) (lines 15–36; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/entity/Payment.java:15:36 -->
```java
@Entity
@Table(name = "payments")
public class Payment {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "merchant_id", nullable = false, length = 100)
    private String merchantId;

    @Column(name = "reference", nullable = false, length = 100)
    private String reference;

    @Column(name = "amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "description", length = 255)
    private String description;
```


`@Id` maps identity, `@Column` names/rules map fields, `@Enumerated(STRING)` stores meaningful enum text rather than fragile ordinal positions. A protected no-argument constructor lets Hibernate instantiate entities. Entities are mutable domain objects; records carry HTTP/event data.


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/repository/PaymentRepository.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/repository/PaymentRepository.java) (lines 13–26; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/repository/PaymentRepository.java:13:26 -->
```java
public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByIdAndMerchantId(UUID paymentId, String merchantId);

    boolean existsByMerchantIdAndReference(
            String merchantId,
            String reference
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.id = :paymentId")
    Optional<Payment> findByIdForUpdate(
            @Param("paymentId") UUID paymentId
    );
}
```


Derived names such as `findByIdAndMerchantId` become tenant-scoped predicates. The explicit lock query uses pessimistic write locking for terminal result application. Do not substitute an unscoped `findById` in a merchant HTTP path. The trusted core still has internal lookups; the public boundary is separately enforced by `MerchantPaymentService`.

## Persistence context and dirty checking

Inside a transaction, loaded entities are managed. `PaymentResultService.process()` changes the managed payment and saves a receipt; Hibernate flushes the payment change at commit even without another explicit `save(payment)`.


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentResultService.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentResultService.java) (lines 43–56; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentResultService.java:43:56 -->
```java
        PaymentStatus resultStatus = parseResultStatus(event.status());

        if (resultStatus == PaymentStatus.SUCCESSFUL) {
            payment.markAsSuccessful();
        } else {
            payment.markAsFailed();
        }

        // Both changes participate in this same database transaction.
        processedEventRepository.save(
                new ProcessedPaymentEvent(event.eventId(), event.paymentId())
        );
    }

```


This transaction is local to Payment's database. Manual Kafka acknowledgement occurs after the service proxy returns/commits. A managed reference outside its transaction is not an authorization guarantee. Avoid relying on lazy-loading entity graphs in JSON responses; return DTOs instead.

## Two concurrency tools, different purposes

Pessimistic row locks serialize work on an existing row. `@Version` adds optimistic stale-write detection; Merchant profile/membership updates require an expected version. Membership administration locks the parent Merchant before mutation, flushes the version change, and appends audit in the same transaction. A database uniqueness failure must escape before retry/read; PostgreSQL rejects further statements in an aborted transaction.

Calling a method on the same Java object bypasses Spring's transaction proxy. Payment uses an injected `PaymentCreationService` so failed creation rolls back before outer `PaymentService` resolves a concurrent idempotency record.

## Testing and limitations

`PaymentServiceIntegrationTest`, `MerchantMembershipRepositoryIntegrationTest`, and Ledger persistence tests use real PostgreSQL plus actual Liquibase migrations. They exercise more than mock repository behavior. `JournalPostingServiceTest` isolates domain checks; neither test style alone proves a complete distributed request.

The 357-test containerization reactor passed without errors; this chapter did not run new tests. The simple Payment/Processor outbox repositories have no locking claim despite using JPA. `@Transactional` somewhere else does not confer cluster-wide publisher safety. See [outbox](09-kafka-outbox-and-processing.md).
