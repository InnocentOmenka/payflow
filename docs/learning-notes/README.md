# PayFlow learning notes — recovered development journey

Recovered: **2026-11-15**. Committed baseline: **d01c43d**. Existing uncommitted five-service containerization work is documented separately. Start with the chronology, then read the numbered chapters. These notes explain actual implementation; code excerpts cite exact repository files/line ranges and are validated against this recovery's source snapshot.

## Reading map

| Note | Learn / inspect |
| --- | --- |
| [00 — History and audit](00-development-history-and-audit.md) | All 23 commits, implementation sequence, original-note gaps and historical corrections |
| [01 — Environment](01-development-environment.md) | Stack, service responsibilities/ports, safe tools and infrastructure boundaries |
| [02 — Java](02-java-fundamentals.md) | Entities/records, interfaces, collections, money, enums, UUID, Instant, exceptions |
| [03 — Spring Boot](03-spring-boot-fundamentals.md) | Startup, DI, MVC validation, security filters, transactions, scheduling and health |
| [04 — Maven](04-maven-and-dependency-management.md) | Parent/reactor, scopes, -pl/-am, profile, executable versus library JAR |
| [05 — Docker](05-docker-and-containerization.md) | Compose versus images, exact Dockerfile, allowlist/cache/non-root, five image results |
| [06 — PostgreSQL/Liquibase](06-postgresql-and-relational-databases.md) | Tables/migrations, constraints, ACID, service ownership and read-only queries |
| [07 — JPA/Hibernate](07-jpa-hibernate-and-spring-data.md) | Mapping, repositories, dirty checking, locking/versioning and proxy boundaries |
| [08 — Payments](08-payments-transactions-and-idempotency.md) | Actual REST contract, ownership, canonical hash, replay/conflict, atomic creation |
| [09 — Kafka/Processor](09-kafka-outbox-and-processing.md) | Contracts, topics/groups, publication, outcomes, retries/DLT and concurrency debt |
| [10 — Ledger/webhooks](10-ledger-and-webhooks.md) | Balanced journals, result receipts, durable webhook claims, signatures/config/rotation |
| [11 — Identity/tenants](11-identity-and-tenant-security.md) | OAuth/OIDC/JWT/JWKS, roles/scopes, machine tokens, memberships, lifecycle and audit |
| [12 — Gateway/testing/Postman](12-gateway-testing-and-postman.md) | Routes/security/transport, test boundaries/counts, PKCE, dated payment/replay evidence |
| [13 — Kubernetes preparation](13-kubernetes-preparation.md) | Objects, Mac/cloud distinction, networking/issuer/storage blockers and phased plan |
| [14 — Architecture decisions](14-architecture-decisions.md) | Eighteen implementation-specific rationales, alternatives and tradeoffs |
| [Current handoff](development-handoff.md) | Safe next-session resume state and approval boundary |
| [Validation and coverage](VALIDATION.md) | Documentation checks, topic coverage matrix and remaining evidence gaps |

## Current request and event flow

```mermaid
flowchart TD
    C[Postman: portal access token] --> G[Gateway: JWT and exact route policy]
    G --> P[Payment: JWT and MerchantPaymentService]
    P --> R[Merchant resolver: Payment machine token]
    R --> M[(Merchant membership and lifecycle)]
    P --> DB[(Payment + idempotency + initiated outbox)]
    DB --> K[Kafka payment-events]
    K --> T[Processor simulator + result outbox]
    T --> KR[Kafka payment-processed]
    KR --> PR[Payment terminal status + receipt]
    KR --> L[Ledger receipt + balanced success journal]
    KR -. implemented/tested; local runtime deferred .-> N[Notification ingestion + durable delivery]
    N -. signed webhook .-> W[Merchant receiver]
```

The resolver call is synchronous authorization before persistence. Kafka consumers progress independently after acceptance. No single transaction spans the diagram. A webhook branch in source/tests does not claim a running local Notification service.

## Completion labels used throughout

| Label | Meaning in this recovery |
| --- | --- |
| Implemented and tested | Present code plus named automated/live evidence, with date and scope |
| Implemented but not fully tested | Code exists but the particular deployment/runtime boundary has not been verified |
| Partially implemented | A foundation exists without a complete workflow, such as user onboarding or deployment preparation |
| Planned | No implementation/deployment evidence; proposals are labeled as such |
| Known technical debt | A documented risk/limitation, not silently fixed during documentation |

**Completed:** authenticated merchant-owned create/read, idempotency/conflict, asynchronous simulated processing, Ledger, webhook implementation/tests, Gateway routing, live Postman payment checks, five built images. **Deferred/not completed:** local Notification deployment, Kubernetes application runtime/connectivity/E2E, Metrics Server/k6/HPA, safe multi-replica Payment/Processor outboxes, self-service onboarding and production hardening.

## Safety and evidence conventions

- Documentation recovery modified only this directory. No code/build/security/infrastructure changes or runtime requests were performed.
- Commands are explained reproducible recipes, not a claim they ran during recovery. Maven/Testcontainers and Postman POST commands have effects if later executed; distinguish them from read-only diagnostics.
- Never reset/recreate Kafka: the recorded active logDir is outside its named-volume mount. Preserve existing PostgreSQL/Keycloak state.
- One active publisher each for Payment and Processor; host instances count alongside future Pods.
- No tokens, passwords, private keys, signing keys or populated secret exports are included. Public client IDs/issuer URLs and development payment/event UUIDs are correlation/configuration, not credentials.
- The original recovery preserved the Git ignore policy. During the subsequent user-approved milestone review, only the root learning-notes exclusion was removed so these 18 documents can be staged normally. Other ignore rules remain unchanged. Commit and push still require approval.
- Historical claims are bounded by Git/session evidence. Earlier milestone documents outside this directory retain their historical statements and were not edited. Unknown original motivations or GUI steps stay unknown.
