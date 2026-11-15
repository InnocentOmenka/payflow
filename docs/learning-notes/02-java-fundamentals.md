# 02 — Java fundamentals grounded in PayFlow

## What and why

Domain code must make amounts, identities, state changes, and missing data explicit. Java 21 supplies records, generics, enums, time types, and a managed runtime. Framework annotations are metadata processed by Spring/Hibernate, not substitutes for domain invariants.

## DTOs are records; persisted domain state is an entity


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/dto/response/PaymentResponse.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/dto/response/PaymentResponse.java) (lines 9–18; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/dto/response/PaymentResponse.java:9:18 -->
```java
public record PaymentResponse(
        String paymentId,
        String merchantId,
        String reference,
        BigDecimal amount,
        String currency,
        PaymentStatus status,
        Instant createdAt
) {
}
```


A record supplies a canonical constructor, accessors such as `paymentId()`, equality, and hash code. Its components are final; immutability is shallow. DTOs avoid leaking JPA entity relationships and persistence internals into HTTP responses.


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/entity/Payment.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/entity/Payment.java) (lines 17–33; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/entity/Payment.java:17:33 -->
```java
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
```


An entity has identity and persistence lifecycle. Private fields and domain methods encapsulate state; the protected no-argument constructor is for JPA. `Payment.markAsSuccessful()` and `markAsFailed()` are actual state-changing methods, not public field mutation. Inheritance appears in `PaymentNotFoundException extends RuntimeException`; a hypothetical card/bank processor strategy is **not implemented**.

## Interfaces, polymorphism, collections

An actual extension boundary is the secret-reader interface:

Source: [shared/webhook-support/src/main/java/com/innocodes/payflow/webhook/SecretReader.java](../../shared/webhook-support/src/main/java/com/innocodes/payflow/webhook/SecretReader.java) (lines 5–8; excerpt).

<!-- excerpt: shared/webhook-support/src/main/java/com/innocodes/payflow/webhook/SecretReader.java:5:8 -->
```java
@FunctionalInterface
public interface SecretReader {
    String resolve(String merchantId, UUID reference, long version);
}
```


Notification depends on a contract rather than a particular secret-store implementation. The development encrypted-file adapter is not a production vault. Spring Data similarly creates an implementation of `PaymentRepository`. `Optional<Payment>` represents absence; `orElseThrow` makes the failure explicit. `List<JournalEntryRequest>` preserves journal lines; `Set` is used for allowed security capabilities; `Map` supports claim/config lookup. A UUID is an identifier, never proof of ownership.

## Money, enums, and time


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/enums/PaymentStatus.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/enums/PaymentStatus.java) (lines 4–9; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/enums/PaymentStatus.java:4:9 -->
```java
public enum PaymentStatus {
    PENDING,
    PROCESSING,
    SUCCESSFUL,
    FAILED
}
```


`SUCCESSFUL` is the exact enum, not `SUCCESS`. Having a PROCESSING enum does not prove every request is persisted in that intermediate state: current creation starts PENDING and result application sets a terminal status.

`BigDecimal` avoids binary floating-point approximation. Use decimal strings when constructing values, compare monetary equality with `compareTo`, and remember `equals` includes scale. `PaymentRequestHasher.normalizeAmount()` strips trailing zeros so 10 and 10.00 identify the same amount. `BigDecimal` itself does not enforce currency, database range, or two decimal places; those need validation. Ledger enforces precision/scale more strictly than the Payment request DTO.

`UUID.randomUUID()` creates identifiers without a central sequence. `Instant.now()` records UTC instants; database timestamps have microsecond precision, so several services truncate timestamps before replay comparison. A global timestamp does not create distributed transaction ordering.

## Execution and testing

Controller JSON becomes `CreatePaymentRequest`, application code builds a `Payment` entity, repositories persist it, and `PaymentResponse` is serialized back. Events are separate records in `shared/event-contracts`. See [payment flow](08-payments-transactions-and-idempotency.md) and [Ledger](10-ledger-and-webhooks.md).

```sh
mvn -pl services/payment-service -am test
```

This existing suite includes Mockito/unit and isolated PostgreSQL tests; it is not a harmless live-database query. The 2026-11-15 focused reactor recorded 13 Payment tests passing. No tests were rerun for this documentation recovery.

## Lessons and limits

Use domain types instead of arbitrary strings where practical; keep transport DTOs distinct from entities; handle absence rather than assuming existence. Do not add payment channels, fees, refunds, or processor strategies merely because generic Java tutorials show them. They are not part of the implemented milestone.
