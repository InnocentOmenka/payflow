# 14 — Architecture decisions, tradeoffs, and deferred work

These are implementation-grounded explanations recovered on 2026-11-15. Git establishes the implementation sequence; it does not establish an original meeting transcript or every alternative considered. Where no explicit decision record exists, the rationale below is an engineering interpretation of the current design. Historical intent beyond that is unknown.

## 1. Microservices for this learning project

Payment intent, processing, accounting, merchant authority and notification delivery have different ownership and failure boundaries. Separate processes let us study asynchronous consistency, independent consumers, bounded HTTP failures and eventual deployment/scaling. The actual root POM and per-service entry points demonstrate this separation. A modular monolith would be simpler to operate and transact across; microservices add networking, schema/version coordination, tracing and deployment overhead. The design supports the learning objective, not a claim that every small fintech product should start with microservices. See [service map](01-development-environment.md).

## 2. PostgreSQL and Liquibase

Relational constraints and transactions protect payment identity and journal integrity. Service-owned Liquibase changelogs make schema evolution repeatable; Hibernate validates instead of silently generating schema. Shared local PostgreSQL hosting is a development convenience, not cross-service ownership. Alternatives include manual SQL and ORM auto-DDL; neither supplies the same reviewed versioned migration history. Production privilege separation, backups and recovery testing are still required. See [schemas](06-postgresql-and-relational-databases.md).

## 3. Atomic payment creation plus outbox intent

`PaymentCreationService.createPayment()` commits Payment, idempotency record and initiated-event outbox together. Publishing Kafka then saving DB could publish a payment that never persisted; saving DB then directly publishing could lose an event when the process fails. The outbox makes publication intent durable with the payment. It deliberately does not claim one atomic transaction with Kafka: delayed publication and duplicates remain. The separate transactional bean also lets uniqueness failure roll back before the outer replay lookup. See [payments](08-payments-transactions-and-idempotency.md).

## 4. Idempotency in a financial API

Ambiguous timeouts require safe repeatable intent. Merchant/key uniqueness plus canonical request hash returns the original payment for equivalent requests and rejects changed requests. Merchant/reference uniqueness is a second business identity constraint. Storing only the key without comparing the request would silently accept a different intended amount. Retrying with a fresh key/reference after an ambiguous result creates a different payment. Current replay returns current PaymentResponse rather than byte-for-byte cached response. Hash delimiter ambiguity and retention/expiry policy remain review topics.

## 5. Kafka for asynchronous processing

`PaymentInitiatedEvent` and `PaymentProcessedEvent` let Processor, Payment, Ledger and Notification progress independently. Payment HTTP need not wait for webhook delivery. Synchronous chaining would be easier to trace initially but couples availability/latency to every downstream service. Kafka introduces partition ordering, lag, retention, retry/DLT and operational responsibilities. A successful POST is not a guarantee every consumer has finished. See [messaging](09-kafka-outbox-and-processing.md).

## 6. Durable consumer duplicate handling

Database commit and Kafka acknowledgement are separate actions; crash between them causes redelivery. Processor processed-payment uniqueness, Payment receipts, Ledger canonical result/journal checks and Notification immutable event/body/receipt semantics protect their respective effects. Producer idempotence alone cannot remove all these duplicates. Repeated or conflicting event identities must be distinguished. Exactly one journal observed is an accounting invariant for the tested payment, not an end-to-end exactly-once delivery guarantee.

## 7. Balanced Ledger journals

`JournalPostingService.validateEntries()` validates positive amounts, precision, both sides and equal totals; `postJournal()` checks actual accounts/currency and persists header/lines transactionally. `PaymentProcessedService` posts only successful captures and records declines without a journal. A mutable single balance field would lose the explanation of the change. The current journal is a modeled accounting record; bank settlement, reconciliation, fees and refunds are not implemented. See [Ledger](10-ledger-and-webhooks.md).

## 8. Keycloak authenticates; PayFlow authorizes domain ownership

Keycloak owns users/login, OAuth grants and token issuance. PayFlow owns merchant lifecycle/membership and payment ownership. A client role is a capability, not a tenant assignment. Delegating every domain decision into JWT claims would make revocation stale until token expiry and couple domain state to identity administration. The Merchant resolver reads current membership/lifecycle; token roles/scopes still gate entry. User registration and first-owner self-service onboarding remain absent. See [identity](11-identity-and-tenant-security.md).

## 9. JWT trust requires multiple checks

`KeycloakAccessTokens.decoder()` uses configured JWKS for RS256 verification and validates issuer, audience, time, bearer type and strict claim shapes. Audience-specific conversion limits roles/scopes. Then operation policy checks portal/machine client identity and capability. Decoding base64 alone proves none of this. Replacing issuer validation with 'signature valid' could accept tokens issued for a different trust boundary. Separate JWKS transport and issuer identity are essential for host/Pod networking.

## 10. Membership as the tenant boundary

Exact issuer/subject maps to one merchant UUID through `merchant_memberships`; clients cannot modify the identity/merchant assignment in updates. Payment compares supplied merchantId with the resolver's readable identifier and scopes reads/replay by merchant and UUID. Platform-only grants, optimistic versions, parent locks and atomic append-only audit prevent self-assignment and stale administration. This intentionally excludes multi-merchant selection, transfer and advanced RBAC. ACTIVE create/read, SUSPENDED read-only, CLOSED/PENDING deny. Revoked bindings remain reserved.

## 11. Gateway and downstream security cooperate

Gateway owns route/method allowlisting, bearer validation, header hygiene, bounded upstream transport and sanitized 502/504. Payment independently validates the forwarded token and tenant; Merchant separately validates Payment's machine identity. Trusting a Gateway-supplied merchant header would weaken this boundary. Gateway does not add service discovery, rate limiting or circuit breakers. Its stateless request path is the first planned HPA target, but downstream bottlenecks still constrain throughput. See [Gateway flow](12-gateway-testing-and-postman.md).

## 12. Docker images versus running Maven

Host Maven uses the host JDK/build cache and produces artifacts; `spring-boot:run` or IntelliJ starts an application from a development classpath. A multi-stage image bundles the packaged JAR with pinned Java21 runtime, UID/GID 10001 and exec entrypoint; it can be launched without Maven/source on the target. Building that artifact is distinct from creating a running container, and neither automatically deploys Kubernetes resources. Runtime environment still determines trusted URLs and secrets. See [Docker milestone](05-docker-and-containerization.md).

## 13. Reactor POM copies versus selected source builds

Maven collects the root's default module descriptors before executing `-pl` and `-am`. Every Dockerfile therefore copies those POMs, preserving parent-relative paths, but only selected service/dependency production sources. Notification's POM is metadata needed for collection; it does not mean Notification is built. Copying the entire repository would send private/irrelevant inputs; the allowlist and explicit copies avoid that. BuildKit caches Maven downloads, while separate host tests avoid Docker-socket access inside builders.

## 14. Kubernetes versus Docker and cloud providers

Kubernetes manages desired state, scheduling, Services and rollouts of container workloads. Docker supplies this project's image-building workflow and local container infrastructure. AWS/Google Cloud provide infrastructure/managed services on which Kubernetes may run; Kubernetes itself is not a cloud account or hosted payment platform. Container images remain portable, but hostnames, identity, storage and policies need environment-specific configuration. A Deployment is not evidence of application correctness. See [Kubernetes preparation](13-kubernetes-preparation.md).

## 15. A Mac can host a local cluster

Docker Desktop runs Linux virtualization and node/container infrastructure on the Mac. Kubernetes client commands talk to that local control plane; the Java containers use the node runtime. This is not native execution of Linux containers by the macOS kernel. The Ready cluster/namespace are platform preparation; no PayFlow workloads were deployed. The built images are ARM64 native to this environment; cross-architecture execution has not been validated.

## 16. EKS/GKE would change operational responsibilities

Managed cloud control planes replace the local desktop control plane, while node management depends on the chosen mode. Cloud IAM, private networking, load balancing, registry distribution, storage classes, credentials, observability and costs require separate decisions. Local plaintext/single-broker development assumptions do not become production-safe simply by moving YAML. No EKS/GKE resources or cloud deployment plan has been implemented. Provider references and the current local boundary are in chapter13.

## 17. Do not horizontally scale Payment or Processor yet

Their repositories SELECT pending rows without claiming them; each replica's scheduler can publish the same row. `@Scheduled` is per process and Kafka producer idempotence does not deduplicate independent publishers. One replica plus default rolling surge or a still-running host instance can already violate the intended single-publisher condition. Consumer idempotency reduces damage but does not fix this producer race. Atomic leased claims/fencing or another reviewed ownership strategy needs separate implementation and crash/concurrency testing before scaling.

## 18. Preserve existing infrastructure through migration

PostgreSQL volumes contain current development records, Keycloak's separate DB contains identities/realm state, Kafka contains events/offsets. Critically, the active Kafka logDir is outside its named-volume mount, so broker recreation risks losing topics even when the volume is retained. Moving Java Pods first avoids unnecessarily moving stateful infrastructure. Kafka advertised-listener reachability and canonical OAuth issuer/JWKS split must be solved without resetting data or weakening security. No destructive migration is authorized by these notes.

## Cross-cutting lesson: evidence before completion claims

Tests on disposable infrastructure, live Postman checks, built images and a Ready cluster each prove different things. Notification has implemented/tested code but deferred local runtime. Five images are built but not running. Kubernetes networking and end-to-end verification, Metrics Server, k6 and HPA remain planned. Keep those boundaries visible when reviewing future milestones.
