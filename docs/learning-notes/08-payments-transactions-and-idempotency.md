# 08 — Payment API, atomic creation, and idempotency

## What we built and why

A client initiates a payment and later observes asynchronous completion. Network failures make a POST response ambiguous: Payment may commit even if the caller times out. Retrying a new intent can charge twice. PayFlow binds a merchant-scoped idempotency key to a canonical request and an existing payment rather than treating every POST as new work.

History: persistence/202 in `166e2be`; idempotency/retrieval in `a49cb7b`; outbox in `cf95eeb`; terminal results in `00cbc3a`; merchant HTTP ownership in `c3d8099`. Current authentication/ownership is not retroactively attributed to the initial API.

## Actual HTTP contract and validation


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/dto/request/CreatePaymentRequest.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/dto/request/CreatePaymentRequest.java) (lines 10–29; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/dto/request/CreatePaymentRequest.java:10:29 -->
```java
public record CreatePaymentRequest(

        @NotBlank(message = "Merchant ID is required")
        String merchantId,

        @NotBlank(message = "Payment reference is required")
        String reference,

        @NotNull(message = "Payment amount is required")
        @DecimalMin(value = "0.01", message = "Payment amount must be greater than zero")
        BigDecimal amount,

        @NotBlank(message = "Currency is required")
        @Pattern(regexp = "NGN", message = "Only NGN is currently supported")
        String currency,

        String description

) {
}
```


Required: nonblank merchantId/reference/currency, nonnull amount >= 0.01, currency exactly NGN. Description is optional. This DTO has no explicit maximum amount, reference length or two-decimal constraint: database/Ledger restrictions are not automatically equivalent HTTP validation. This discrepancy is technical debt, not a feature added by documentation.

| Route | Success | Important failures |
| --- | --- | --- |
| POST `/api/v1/payments`, required `Idempotency-Key` | 202, PaymentResponse | 400 invalid input/key; 401 auth; 403 ownership/capabilities; 409 conflicting key/reference; 503 resolver unavailable |
| GET `/api/v1/payments/{paymentId}` | 200, PaymentResponse | 401/403; generic 404 absent or other tenant; 503 resolver unavailable |

`PaymentResponse` contains paymentId, merchantId, reference, amount, currency, status, createdAt. UUID path parsing is distinct from ownership. POST 202 means accepted/persisted, not that Kafka, Ledger, or webhook delivery have completed. Terminal enum is SUCCESSFUL or FAILED. No external financial authorization or settlement is performed; Processor is a simulator.

## Secure entry and execution flow

Client → Gateway JWT/path policy → original bearer forwarded → Payment JWT policy → `MerchantPaymentService` → `MerchantAccessClient` machine call → Merchant active membership/lifecycle → core `PaymentService` → database transaction.


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/service/MerchantPaymentService.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/service/MerchantPaymentService.java) (lines 24–32; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/service/MerchantPaymentService.java:24:32 -->
```java
    public PaymentResponse initiatePayment(CreatePaymentRequest request, String idempotencyKey) {
        var jwt = authorization.require("payment.create");
        var access = merchants.resolve(jwt.getClaimAsString("iss"), jwt.getSubject());
        if (!"ACTIVE".equals(access.status()) || !access.merchantId().equals(request.merchantId()))
            throw new AccessDeniedException("Access is denied");
        return payments.initiatePayment(new CreatePaymentRequest(access.merchantId(), request.reference(),
                request.amount(), request.currency(), request.description()), idempotencyKey);
    }

```


The merchant ID supplied by the client is compared with server-resolved ownership before replay lookup. A forged X-Merchant header never grants access. ACTIVE permits create/read, SUSPENDED read only, PENDING/CLOSED deny. GET and replay lookup use merchant + payment UUID. Membership is checked anew even for an existing key; replay does not bypass revocation. See [security](11-identity-and-tenant-security.md).

## Hashing and existing-key resolution


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentRequestHasher.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentRequestHasher.java) (lines 15–34; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentRequestHasher.java:15:34 -->
```java
    public String hash(CreatePaymentRequest request) {
        String canonicalRequest = String.join("|",
                request.merchantId(),
                request.reference(),
                normalizeAmount(request.amount()),
                request.currency(),
                request.description() == null ? "" : request.description()
        );

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(
                    canonicalRequest.getBytes(StandardCharsets.UTF_8)
            );

            return HexFormat.of().formatHex(hashBytes);

        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "SHA-256 algorithm is not available",
```


`normalizeAmount()` uses `stripTrailingZeros().toPlainString()`. Null description becomes empty, so these are equivalent in the hash. The hash is based on canonical field values, not raw JSON whitespace or property order. The delimiter-based serialization does not include field-length framing; ambiguous delimiter-bearing inputs deserve future review. A cryptographic digest does not repair ambiguity in its input encoding.


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentService.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentService.java) (lines 54–65; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentService.java:54:65 -->
```java
        String requestHash = paymentRequestHasher.hash(request);

        Optional<IdempotencyRecord> existingRecord =
                idempotencyRecordRepository.findByMerchantIdAndIdempotencyKey(
                        request.merchantId(),
                        idempotencyKey
                );

        // Resolve an existing idempotency key before checking the reference.
        if (existingRecord.isPresent()) {
            return resolveExistingRequest(existingRecord.get(), requestHash);
        }
```



Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentService.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentService.java) (lines 113–129; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentService.java:113:129 -->
```java
    private PaymentResponse resolveExistingRequest(
            IdempotencyRecord record,
            String requestHash
    ) {
        if (!record.getRequestHash().equals(requestHash)) {
            throw new IdempotencyKeyConflictException(
                    "This Idempotency-Key has already been used with a different request"
            );
        }

        Payment payment = paymentRepository.findByIdAndMerchantId(record.getPaymentId(), record.getMerchantId())
                .orElseThrow(() -> new IllegalStateException(
                        "Payment associated with idempotency record was not found"
                ));

        return toPaymentResponse(payment);
    }
```


Same merchant/key + same hash returns the existing payment's **current** state, not cached original response bytes. Same key + changed hash throws `IdempotencyKeyConflictException` → 409. New key + existing merchant/reference also returns 409. Different merchants have separate key spaces, but a caller cannot choose a foreign merchant to use them. The key is nonblank and at most 255 characters; it is not an authentication secret.

## Atomic persistence and concurrency

`PaymentCreationService.createPayment()` is public and `@Transactional`. It saves `payments`, `idempotency_records`, and `outbox_events` in one PostgreSQL transaction. The saved initiated event carries the same payment/merchant/reference/amount/currency and an event UUID.


Source: [services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentCreationService.java](../../services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentCreationService.java) (lines 87–100; excerpt).

<!-- excerpt: services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentCreationService.java:87:100 -->
```java
        String payload = jsonMapper.writeValueAsString(event);

        OutboxEvent outboxEvent = new OutboxEvent(
                eventId,
                "PAYMENT",
                savedPayment.getId(),
                "PaymentInitiated",
                payload,
                createdAt
        );

        outboxEventRepository.save(outboxEvent);

        return new PaymentResponse(
```


There is no atomic commit across PostgreSQL and Kafka. The outbox records durable publication intent in the database transaction; a scheduler later publishes it. Do not send Kafka first and assume a subsequent DB save cannot fail.

Uniqueness constraints resolve simultaneous POSTs. `PaymentService.initiatePayment()` catches `DataIntegrityViolationException` **after** the separate creation transaction rolls back, re-queries merchant/key, and resolves a concurrent matching request. Without a concurrent record it distinguishes the reference constraint or rethrows. Querying inside the aborted transaction was deliberately avoided.

## Result updates and tests

`PaymentResultConsumer.consume()` deserializes the shared result, calls `PaymentResultService.process()`, then acknowledges. The service checks event receipt, locks Payment, checks event details against the original intent, and marks terminal status plus receipt in one transaction. Payment terminal methods reject transitions from already-terminal state. New conflicting result event IDs are not silently accepted as harmless replay.

`PaymentServiceIntegrationTest` uses PostgreSQL to test transactions, replay/races, and conflicts. `PaymentServiceTest` covers core decisions. The lifecycle module tests authenticated tenant isolation/revocation and the whole success/decline pipeline. The live payment/replay trace independently found one merchant/reference payment, one merchant/key record, one initiation event, one Processor record and one balanced journal; see [trace](12-gateway-testing-and-postman.md).

## Lessons, commands, and limits

```sh
mvn -pl services/payment-service -am test
```

This recorded command uses disposable test infrastructure; not executed during recovery. Payment's 13 tests passed within the 357-test packaging reactor. POST timeout does not prove rollback: retain the same key/body and retrieve/replay. There is no public payment list/update/refund/cancel API. Publisher scaling, amount-boundary alignment, operational retention and production idempotency expiry policy are not completed.
