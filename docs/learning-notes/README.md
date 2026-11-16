# PayFlow learning notes — recovered development journey

Recovered: **2026-11-15**; current deployment review: **2026-11-16**. Committed baseline: **b32244f**. Chapters 15–24 record the subsequent Kubernetes work, currently uncommitted. Start with the chronology, then read the numbered chapters. These notes explain actual implementation; code excerpts cite exact repository files/line ranges and are validated against this recovery's source snapshot.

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
| [15 — Image import and network diagnostics](15-kubernetes-image-import-and-network-diagnostics.md) | Five images in node containerd; actual restricted Pod, protocol results, cleanup and Kafka blocker |
| [16 — Kafka bridge networking](16-kafka-networking-bridge.md) | Additive TCP bridge, ExternalName alias, actual advertised-broker reconnect, cleanup and rollback |
| [17 — Gateway deployment](17-gateway-kubernetes-deployment.md) | Gateway-only one-replica Deployment/Service, verified health/security/connectivity; authenticated GET pending |
| [18 — Backend handover preparation](18-backend-kubernetes-handover.md) | Four zero-replica deployments/services, source findings, safe cutover and rollback; live validation unavailable |
| [19 — Post-restart Milestone 4 review](19-post-restart-milestone-4-review.md) | Read-only audit, all eight actual manifests, Processor probe defect and activation gates |
| [20 — Safe infrastructure recovery](20-safe-infrastructure-recovery.md) | Existing identity containers/bridge restored, Kafka 4/4, Gateway checks, five images, corrected worker and seven server dry runs |
| [21 — Controlled activation Secret gate](21-controlled-activation-secret-gate.md) | Preflight passed host/dependency checks; backend-local missing; no workloads applied or activated |
| [22 — Secure backend Secret provisioning](22-secure-backend-secret-provisioning.md) | Shared DB credentials validated read-only in four databases; backend-local created via stdin; metadata/key-only verification |
| [23 — Controlled backend activation](23-controlled-backend-activation.md) | Four backend singletons activated with Never preflights; Gateway cutover; machine auth/read-only checks; human GET pending |
| [24 — Single approved payment verification](24-single-payment-e2e-verification.md) | One NGN 10 payment audited SUCCESSFUL; both outboxes published, one balanced journal, zero lag; read-only evidence and limits |
| [25 — Final Kubernetes review](25-kubernetes-final-review.md) | 28-file proposed commit scope, excluded paths, validation, risks and semantic message; no staging/commit |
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

**Completed:** existing backend implementation/tests, five Java 21 images imported into node containerd, Kafka INTERNAL bridge/ExternalName reconnect, secure backend Secret provisioning, and all five Kubernetes application Deployments at one replica. Gateway routes to http://payment-service:8081; Payment resolves Merchant through http://merchant-service:8086 with the existing Keycloak machine client. The one approved NGN 10 Postman payment 8810ac87-1143-4c9d-a100-8b42f319c577 is SQL-audited SUCCESSFUL: both outboxes published, one Processor result, one balanced POSTED journal, no duplicate persisted result, Kafka lag zero. See [activation](23-controlled-backend-activation.md) and [payment audit](24-single-payment-e2e-verification.md).

**Limits:** authenticated human GET was prepared but not independently observed by Codex for the new payment; no exactly-once delivery or throughput claim. Historical chapter17's existing-payment GET was later user-confirmed. Kafka active /tmp/kafka-logs is still outside the expected named-volume mount; the manually managed --rm bridge must be checked after restarts. **Deferred:** Notification runtime, Metrics Server/k6/HPA, safe multi-replica Payment/Processor publishers, production secret storage/TLS/backups/provider settlement and other production hardening.

## Safety and evidence conventions

- Documentation recovery modified only this directory. No code/build/security/infrastructure changes or runtime requests were performed.
- Commands are explained reproducible recipes, not a claim they ran during recovery. Maven/Testcontainers and Postman POST commands have effects if later executed; distinguish them from read-only diagnostics.
- Never reset/recreate Kafka: the recorded active logDir is outside its named-volume mount. Preserve existing PostgreSQL/Keycloak state.
- One active publisher each for Payment and Processor; host instances count alongside Pods; Recreate does not fence a host or failed node.
- No tokens, passwords, private keys, signing keys or populated secret exports are included. Public client IDs/issuer URLs and development payment/event UUIDs are correlation/configuration, not credentials.
- The original recovery preserved the Git ignore policy. During the subsequent user-approved milestone review, only the root learning-notes exclusion was removed so these 18 documents can be staged normally. Other ignore rules remain unchanged. That 26-file milestone was approved, committed and pushed as b32244f; the current preparation-note changes remain uncommitted.
- Historical claims are bounded by Git/session evidence. Earlier milestone documents outside this directory retain their historical statements and were not edited. Unknown original motivations or GUI steps stay unknown.
