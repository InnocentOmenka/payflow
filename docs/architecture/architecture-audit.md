# PayFlow 2.0 architecture audit — 2026-11-19

Baseline HEAD8536733, Java21.0.12, Maven3.9.16, Boot4.1.2, Cloud2025.1.4. Keep versions:
[official compatibility](https://spring.io/projects/spring-cloud/) covers Boot4.1.
Nine default reactor modules: event-contracts, webhook-support, security-support,
Gateway, Merchant, Payment, Processor, Ledger, Notification. Payment-lifecycle profile
adds integration-tests/payment-lifecycle. Notification has real durable webhook
implementation/tests, not just a scaffold; local runtime deployment remains absent.

Existing HTTP: Gateway POST /api/v1/payments and GET /api/v1/payments/{id}; Merchant
catalog/lifecycle, membership administration and internal membership resolver;
Ledger management health. Gateway is stateless, fail-closed, exact route policy.
Keycloak owns passwords/JWT issuer. Existing roles/scopes target merchant APIs;
customer account roles are not provisioned in the existing running realm.

Existing event contracts: PaymentInitiated -> payment-events keyed payment UUID;
Processor simulates reference-based outcomes -> PaymentProcessed/payment-processed;
independent Payment/Ledger/Notification consumers. Merchant configuration outbox ->
merchant-webhook-config. Manual acknowledgements follow DB commit. Ledger deduplicates
payload business eventId, not Processor outbox row ID. Delivery is at least once.
At baseline Payment/Processor outboxes lacked cross-publisher claims. This implementation
adds row-locked claims; existing deployed binaries remain unchanged and singleton.

Existing databases: payflow_merchant/payment/processor/ledger/notification, independently
migrated. The existing Ledger posts merchant capture clearing/payable accounts; it
is not an authoritative customer wallet store. No wallet balances/customer provisioning,
Paystack, Redis/Guardian implementation or root CI workflow was found. Frontend is
an untracked React scaffold and is preserved, not part of backend implementation.

Runtime read-only snapshot: five application Deployments1/1; existing Gateway HPA
1..3/60% active. PostgreSQL healthy; Kafka/bridge/Keycloak running. Preserve dependency
containers and data. Kafka logDir storage mismatch remains an operational risk.

Uncommitted IDE/AGENTS/docs/frontend/Postman/Gateway HPA/load work is protected by
initial SHA256 manifest /private/tmp/payflow2-existing-work.json and an index snapshot.
No reset/stage/commit/push. Testcontainers fixtures are disposable, not those databases.
Baseline mvn verify completed before implementation:442 tests passed in4m22s.
Final verification evidence is recorded in docs/testing/test-report.md; old XML reports
are not substituted for a fresh run.
