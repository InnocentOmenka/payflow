# 12 — Gateway, automated evidence, and the live Postman walkthrough

## What and why

Gateway presents one HTTP entry point and rejects unsupported operations early, while Payment retains its own authentication and tenant decisions. Duplicating these different boundaries prevents a route/proxy mistake from granting business ownership. It does not make Gateway a tenant database or replace downstream security.

History: `bf589bc` introduced a runnable deny-all foundation; `d01c43d` added exactly two Payment routes. No service discovery, retry filter, rate limiter or circuit breaker was introduced.

## Actual routes, methods, and security


Source: [services/api-gateway/src/main/resources/application.yml](../../services/api-gateway/src/main/resources/application.yml) (lines 8–18; excerpt).

<!-- excerpt: services/api-gateway/src/main/resources/application.yml:8:18 -->
```yaml
          routes:
            - id: payment-create
              uri: ${PAYFLOW_PAYMENT_SERVICE_URL:http://localhost:8081}
              predicates:
                - Path=/api/v1/payments
                - Method=POST
            - id: payment-retrieve
              uri: ${PAYFLOW_PAYMENT_SERVICE_URL:http://localhost:8081}
              predicates:
                - Path=/api/v1/payments/{paymentId}
                - Method=GET
```



Source: [services/api-gateway/src/main/java/com/innocodes/payflow/gateway/GatewaySecurityConfiguration.java](../../services/api-gateway/src/main/java/com/innocodes/payflow/gateway/GatewaySecurityConfiguration.java) (lines 24–32; excerpt).

<!-- excerpt: services/api-gateway/src/main/java/com/innocodes/payflow/gateway/GatewaySecurityConfiguration.java:24:32 -->
```java
        return ResourceServerHttpSecurity.configure(http, audience)
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/payments")
                            .access((authentication, context) -> new AuthorizationDecision(allowed(authentication.get(), "payment.create")))
                        .requestMatchers(HttpMethod.GET, "/api/v1/payments/{paymentId}")
                            .access((authentication, context) -> new AuthorizationDecision(allowed(authentication.get(), "payment.read")))
                        .anyRequest().denyAll()).build();
    }
```


POST create requires payment.create; GET one UUID requires payment.read. The portal client, Payment audience, bearer type, subject and Payment API role are checked after JWT signature/time/issuer verification. GET `/actuator/health` is anonymous. All other routes/methods, internal resolver, extra Actuator paths and unknown paths remain denied. An anonymous denial can be 401; authenticated denial can be 403 rather than 404.


Source: [services/api-gateway/src/main/java/com/innocodes/payflow/gateway/GatewaySecurityConfiguration.java](../../services/api-gateway/src/main/java/com/innocodes/payflow/gateway/GatewaySecurityConfiguration.java) (lines 46–54; excerpt).

<!-- excerpt: services/api-gateway/src/main/java/com/innocodes/payflow/gateway/GatewaySecurityConfiguration.java:46:54 -->
```java
    RequestHttpHeadersFilter removeUntrustedIdentityHeaders() {
        return (headers, request) -> {
            var forwarded = new HttpHeaders();
            forwarded.putAll(headers);
            forwarded.headerNames().stream().filter(this::identityHeader).toList().forEach(forwarded::remove);
            return forwarded; // Authorization, Idempotency-Key and content headers remain unchanged.
        };
    }

```


The filter removes untrusted X-User/X-Merchant/X-Principal/X-Authenticated prefixes and selected exact identity headers. Authorization, Idempotency-Key, body/path/query are preserved. Payment revalidates the JWT and calls Merchant before core work; headers are never a shortcut to ownership.

Gateway's JDK client uses 2s connect and 3s response/read timeout defaults, no redirects and no automatic POST retries. `GatewayUpstreamErrors.unavailable()` returns sanitized 502 for transport failure or 504 for timeout before response commit. A late streaming failure may terminate a committed response. Timeout is ambiguous about downstream commit; replay the same intent/key, not a fresh payment.

## Automated tests: what each boundary proves

| Evidence | Meaning / limitation |
| --- | --- |
| Mockito/domain unit tests | Isolated decisions and error behavior; no real network/DB guarantee |
| PostgreSQL Testcontainers | Actual schema, constraints, transactions, lock/version/concurrent behavior in disposable databases |
| Kafka Testcontainers | Real serialization, consumers, outboxes, retry/DLT and receipt behavior; not existing broker configuration |
| GatewaySecurityIntegrationTest | Real Gateway/security plus ephemeral RSA/JWKS and mock upstream: methods, forwarding, stripping, rejection and upstream failures |
| PaymentLifecycleTest | Real service contexts, DBs, Kafka, configuration projection, success/decline, Ledger and independent signature-checking receiver |
| MerchantAccessClientTest | Machine token/resolver failures, invalid responses, missing credentials and redirect denial |
| infra/keycloak Python tests | Realm/helper/verifier contract; not proof of every live user assignment |


Source: [integration-tests/payment-lifecycle/src/test/java/com/innocodes/payflow/lifecycle/PaymentLifecycleTest.java](../../integration-tests/payment-lifecycle/src/test/java/com/innocodes/payflow/lifecycle/PaymentLifecycleTest.java) (lines 182–188; excerpt).

<!-- excerpt: integration-tests/payment-lifecycle/src/test/java/com/innocodes/payflow/lifecycle/PaymentLifecycleTest.java:182:188 -->
```java
    @Test void successfulPaymentPostsOneBalancedJournalAndDeliversSignedWebhook() throws Exception {
        exercise("CAPTURE", PaymentStatus.SUCCESSFUL);
    }

    @Test void declinedPaymentCreatesNoJournalAndDeliversSignedFailureWebhook() throws Exception {
        exercise("DECLINE", PaymentStatus.FAILED);
    }
```


The opt-in harness uses one fresh PostgreSQL container with separate service databases and a fresh Kafka container. Service-specific class/resource loading prevents same-named application.yml and Liquibase resources colliding. Existing real business classes/consumers/workers run; no fabricated terminal result substitutes for processing. Synthetic signed identity/JWKS/client-credentials responses exercise security without using live Keycloak. Fixtures activate an isolated merchant and ephemeral signing keys. The receiver independently computes HMAC over exact bytes and checks freshness/context. Decline waits for Ledger receipt before asserting no journal.

Use the **test phase** for this reactor harness; repackaged service Boot JARs are not ordinary library classpath artifacts. Existing instructions: [integration-tests/payment-lifecycle/README.md](../../integration-tests/payment-lifecycle/README.md).

## Recorded test results: do not combine different selections

| Date / milestone | Result | Evidence |
| --- | --- | --- |
| 2026-11-12 original lifecycle milestone | 102 passed | integration-test README; selected security/Merchant/HTTP/lifecycle suites at that revision |
| 2026-11-12 Slice 4 | 124 passed | TENANT-AUTHORIZATION.md; authenticated pipeline + resolver/client/revocation selection |
| 2026-11-12 Gateway routing | 107 passed | Gateway README: shared security 59 + Gateway 48 |
| 2026-11-15 five-service containerization | 357 passed; 0 failure/error/skip | Existing Surefire XML and `/tmp/payflow-containerization-tests.log`: webhook 2, security 59, Gateway 48, Merchant 154, Payment 13, Ledger 81 |

Processor has no dedicated tests and is covered through pipeline execution; Notification was not selected in the 357-test reactor. Earlier membership/Notification guides record 394 across a broader different selection, not the same run. No test suite or live request was executed by this documentation recovery. `/tmp` logs are ephemeral evidence, not permanent committed artifacts.

```sh
mvn -B -ntp -pl services/api-gateway,services/merchant-service,services/payment-service,services/transaction-processor,services/ledger-service -am clean verify
mvn -Ppayment-lifecycle -pl integration-tests/payment-lifecycle -am \
  -Dtest=PaymentLifecycleTest,MerchantAccessClientTest -Dsurefire.failIfNoSpecifiedTests=false test
```

## Postman PKCE and intentional request state

Actual import files: [docs/postman/gateway-payment/gateway-payment.postman_collection.json](../../docs/postman/gateway-payment/gateway-payment.postman_collection.json) and [docs/postman/gateway-payment/local.postman_environment.json](../../docs/postman/gateway-payment/local.postman_environment.json). Exact clicks/settings and read-only SQL/Kafka diagnostics are in [docs/postman/gateway-payment/README.md](../../docs/postman/gateway-payment/README.md); keep that detailed operational recipe as a single source rather than duplicating it here.

Import both files in Postman Desktop; select `PayFlow Gateway - LOCAL private values`; open collection Authorization → OAuth2 Authorization Code with PKCE, S256. Portal client is public (no client secret); use access token, not ID token. Auth/token endpoints are under localhost:8180/realms/payflow. Requested scope is openid payment.create payment.read. Keep tokens private/local and Share Token off; never export populated credentials.

Only localhost:8181/callback was allowed in the recorded Keycloak inspection. Hosted Postman callbacks were not registered. The collection's built-in popup path keeps Authorize using browser off; if the GUI substitutes a hosted callback, stop and obtain approval before realm changes. User confirmed later live Postman checks; the exact browser/UI clicks used are not independently recorded, so do not infer callback changes or new grants.

Request 01 generates a fresh UUID reference/key and freezes exact body, disarming `start_new_payment`. Its script captures payment_id on 202. Retrieval uses that ID. Request 03 reuses exactly the stored key/body and asserts same UUID; it can recover a lost original response. `pm.execution.skipRequest()` blocks accidentally creating another intent unless explicitly rearmed. Negative requests preserve that positive snapshot.

Verified user session: creation 202; retrieval 200; exact replay 202/same ID; changed-body key conflict 409; no-auth 401; unowned merchant 403; unknown payment 404; invalid amount/currency 400. These are completed live checks reported in the session, not requests replayed in this recovery. The foreign-identifier negative is not a two-real-user cross-tenant retrieval test; automated cases cover that separately.

## Recorded live payment and replay evidence

Payment: `bd1ac6cb-f0c1-479e-a861-e72a0413c5ef`, merchant `MER-DEV-MEMBERSHIP-001`, NGN 10.00. Original reference `POSTMAN-LIVE-50F60180-FBFB-4138-986D-A1517B6BA6A9`; key `postman-406defb8-fa84-4c1b-9ede-21295bdf2c91`. These are development correlation identifiers, not credentials. All times below are UTC, 2026-11-13.

| Stage | Read-only trace evidence |
| --- | --- |
| Payment and key | One payment, one merchant/key record; created 14:55:30.345265; SUCCESSFUL |
| Initiation | One PUBLISHED outbox event `2139b2d7-f5de-4dc3-9736-11a27dd1599f`; published 14:55:31.197438 |
| Kafka/Processor | payment-events partition 0 offset 6; one processed_payments record for that event; SUCCESSFUL at 14:55:31.233676 |
| Result publication | Processor outbox row `647777a6-f0a9-4a6e-a572-412797a57af5`; payload event `2c564746-64ed-4ace-9eed-e2694d901c95`; PUBLISHED |
| Kafka/Payment receipt | payment-processed partition 0 offset 5; Payment receipt 14:55:32.090386 |
| Ledger | One POSTED journal `28f7eaf8-1428-4e86-8f57-ebd9b1c1534d`; 14:55:32.406581; debit 1001 = 10, credit 2001 = 10, difference 0 |
| Groups/logs | Processor/Payment/Ledger lag zero at inspection; no matching IDs in inspected service logs, so no request-level log corroboration |
| Notification | No active group member; partition 0 lag 2; no live webhook outcome established |

The later replay database check confirmed identical IDs and one row/event/journal at each requested stage. This proves no duplicate persisted effects were found; SQL alone cannot count how many times Postman sent an HTTP request. Kafka offsets and lag are dated evidence and may change/expire; do not label them current indefinitely.

## Reproduce only read-only diagnostics

```sh
docker exec -i payflow-postgres psql -X -U payflow_user -d payflow_payment \
  -v ON_ERROR_STOP=1 <<'SQL'
BEGIN READ ONLY;
SELECT count(*) FROM payments
WHERE merchant_id='MER-DEV-MEMBERSHIP-001'
AND reference='POSTMAN-LIVE-50F60180-FBFB-4138-986D-A1517B6BA6A9';
SELECT count(*) FROM idempotency_records
WHERE merchant_id='MER-DEV-MEMBERSHIP-001'
AND idempotency_key='postman-406defb8-fa84-4c1b-9ede-21295bdf2c91';
SELECT id,status FROM outbox_events
WHERE aggregate_id='bd1ac6cb-f0c1-479e-a861-e72a0413c5ef' AND event_type='PaymentInitiated';
COMMIT;
SQL
```

Full processor/Ledger/balance queries remain in the Postman README. A manual Kafka read at a known offset does not join an application group:

```sh
docker exec payflow-kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic payment-events --partition 0 --offset 6 \
  --max-messages 1 --timeout-ms 5000 --consumer-property enable.auto.commit=false \
  --property print.key=true --property print.partition=true --property print.offset=true
rg --fixed-strings 'bd1ac6cb-f0c1-479e-a861-e72a0413c5ef' /tmp/payflow-live-payment.log
```

For the result use topic payment-processed offset 5 partition 0. Verify the UUID in the returned record; retention can remove old offsets. No `rg` match exits1 and is not proof of payment failure. Do not dump Authorization headers, private files or arbitrary token payloads into shared logs/notes.
