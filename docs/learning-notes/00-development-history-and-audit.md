# 00 — Development history, evidence, and documentation audit

## Scope and evidence rules

Recovered on 2026-11-15 against HEAD `d01c43d`, plus the existing uncommitted five-service containerization changes. All 23 reachable commits were enumerated from the initial commit; changed-file lists and relevant implementation diffs were inspected alongside current source, migrations, tests, configuration and service guides. The first commit is the earliest available evidence, not a complete diary of work before Git.

The notes distinguish four evidence types:

1. **Committed history:** `git show <commit>` establishes when a recorded implementation landed.
2. **Current source:** establishes what code is present, including uncommitted packaging work; not proof it is running.
3. **Recorded test/build evidence:** existing Surefire XML, build logs, and milestone guides. Counts have scope/date; they are not fresh results from this recovery.
4. **Dated live evidence:** the preceding user session's Postman/database/Kafka trace and Kubernetes confirmation. Those checks were not rerun while writing documentation.

Original developer motivations beyond the recorded code/guides are unknown. Architecture explanations describe the design's rationale/tradeoffs and identify inference rather than inventing meeting history.

## Complete recorded sequence

| Commit date | Commit | Subject | Verified interpretation |
| --- | --- | --- | --- |
| 2026-11-04 | `166e2be` | feat(payment): implement payment persistence with PostgreSQL | Root reactor and service scaffolds; Payment POST/persistence/validation, PostgreSQL Compose and first migration. Other service POMs are scaffolds, not completed services. Initial history included generated target files. |
| 2026-11-05 | `a49cb7b` | feat(payment): add idempotency and request conflict handling | Request idempotency, hashing, conflicts, retrieval, transactional creation and tests; generated build output removed from tracking. |
| 2026-11-05 | `cf95eeb` | feat(payment): implement transactional outbox pattern | Atomic PaymentInitiated outbox insertion; event initially lived in Payment DTO package. |
| 2026-11-05 | `ab6d8a7` | feat(payment): publish outbox events to Kafka | Kafka infrastructure and scheduled Payment outbox publication after broker acknowledgement. |
| 2026-11-07 | `cc03d4e` | feat(processor): implement asynchronous payment processing | Processor consumer, simulator, processed-payment/result outbox; initiated event moved into shared/event-contracts; processed event contract added. |
| 2026-11-08 | `a3137e8` | feat(processor): add Kafka retry and dead letter handling | Processor retry/DLT handling. Also adds Payment-result placeholder files, not yet the working status-update implementation. |
| 2026-11-09 | `dc99639` | chore(infrastructure): add Kafka UI | Kafka UI added to Compose. |
| 2026-11-09 | `00cbc3a` | feat(payment): handle asynchronous payment results | Actual Payment-result consumer/service, receipt migration wiring, row lock, terminal state handling. |
| 2026-11-10 | `0ef7b09` | feat(ledger): integrate processed payment Kafka events | Ledger implementation and event integration land together in recorded history: accounts, balanced journals, receipts, Kafka/DLT tests. No earlier separate ledger-foundation commit exists here. |
| 2026-11-10 | `0d5335f` | feat(notification): deliver durable signed merchant webhooks | Durable signed webhooks: JDBC ingestion/claims/attempts, HTTP protections, retry and Kafka recovery. |
| 2026-11-10 | `4e60121` | feat(merchant): add registration profiles and lifecycle management | Merchant business profile/registration/lifecycle implementation and tests; later security deliberately restricts these HTTP routes. |
| 2026-11-10 | `ee96ba6` | feat(webhooks): add shared configuration and secret-provider contracts | Shared webhook configuration contract and secret reader/writer abstractions with development encrypted-file adapter. |
| 2026-11-10 | `bdd9570` | feat(merchant): manage webhook keys and publish versioned configuration | Merchant key provisioning/rotation and versioned configuration outbox with snapshots. |
| 2026-11-10 | `b2fd7b0` | feat(notification): consume durable merchant webhook configuration | Notification durable config projection replaces temporary static destination lookup; key readiness/freshness checks. |
| 2026-11-10 | `3c3e42f` | docs(webhooks): record rotation and recovery validation | Checkpoint validation documentation for webhook rotation/recovery; documentation commit, not a new feature. |
| 2026-11-11 | `854d496` | chore(identity): add isolated Keycloak realm and client configuration | Isolated Keycloak Compose stack, realm/client model, PKCE helper, verification tests. |
| 2026-11-11 | `948cdbc` | feat(security): add fail-closed JWT resource server protection | Shared fail-closed JWT security; protected business routes are initially denied while background workers remain. |
| 2026-11-11 | `bc93ee5` | feat(merchant): persist merchant principal memberships | Exact human principal memberships persisted; membership table/version/identity constraints. |
| 2026-11-12 | `85445ae` | feat(merchant): complete membership administration | Platform-only membership create/list/role-change/revoke and append-only transactional audit; login-helper fixes. |
| 2026-11-12 | `c9b5661` | test(integration): verify end-to-end payment lifecycle | Opt-in real PostgreSQL/Kafka lifecycle test harness; original scenarios use core application entry. Later Slice 4 changes them to authenticated HTTP. |
| 2026-11-12 | `c3d8099` | feat(security): enforce merchant payment ownership | Merchant-owned internal resolver, Payment machine client, user auth, tenant-scoped create/read, lifecycle/revocation and failure tests. |
| 2026-11-12 | `bf589bc` | feat(gateway): establish secure gateway foundation | Runnable Gateway foundation; imports shared fail-closed security, no proxy routes yet. |
| 2026-11-12 | `d01c43d` | feat(gateway): route authenticated payment requests | Two explicit authenticated Payment routes, token forwarding, identity-header stripping, bounded transport failures and mock-upstream tests. |

## Work after HEAD: do not mistake it for committed/deployed history

- 2026-11-13 live development verification: approved local merchant activation and additive portal subject/role repairs preceded the successful Gateway payment flow. These are session observations, not new Git commits or an instruction to reapply realm changes.
- The Postman collection/environment and walkthrough were prepared in `docs/postman/gateway-payment/`; user subsequently confirmed creation/retrieval/replay/conflict/authentication/authorization/validation. Tokens and private passwords are deliberately absent.
- Payment `bd1ac6cb-f0c1-479e-a861-e72a0413c5ef` was traced by read-only SQL and Kafka record inspection; a later read-only replay check found unchanged counts. See [evidence](12-gateway-testing-and-postman.md).
- Kubernetes is user-confirmed Ready at v1.36.1, namespace `payflow` exists. This is cluster infrastructure, not application deployment.
- 2026-11-15 containerization: five images built; 357 focused tests passed. Seven packaging/context files remain uncommitted. No built application container has been run and no PayFlow Kubernetes Deployment created. See [Docker](05-docker-and-containerization.md).

## Original-note audit and recovery actions

| Existing material | Audit finding | Recovery |
| --- | --- | --- |
| 01 environment | Useful tooling foundation; Compose described mainly as PostgreSQL; destructive teardown examples and stale volume generalization | Current service/infrastructure map and safe inspection; explicit Kafka writable-layer warning |
| 02 Java | Useful records/enums/BigDecimal explanations; invented card/bank processor classes mixed with project examples | Actual DTO/entity/SecretReader examples; label unavailable features; retain money/time/Optional concepts |
| 03 Spring Boot | Useful DI/MVC/transactions; old core Payment entry and copied development password/config | Current merchant boundary, filter ordering, configuration without secret values, proxy/health caveats |
| 04 Maven | Empty file | Full reactor, dependency scopes, test/profile, JAR and image-build explanation |
| 05 Docker | Generic image/container/Compose foundation; no actual five-image milestone and unsafe lifecycle commands | Actual Dockerfile, allowlist, packaging, pinned digests, image results and limitations |
| 06 PostgreSQL | Useful relational/ACID/index concepts; incomplete current service schemas and repeated development password | Actual migration/table inventory, constraint semantics, safe SELECT and ownership |
| 07 JPA | Useful ORM/persistence-context fundamentals; incomplete current locking/ownership story | Actual repository, dirty checking, version/lock and transaction-proxy boundaries |
| development-handoff | Stopped before membership completion; said tenant authorization absent and Payment denied | Replaced with linked current resume state and explicit next approval boundary |

Missing material recovered into chapters 08–14: idempotency, outbox/Kafka/Processor, Ledger/webhooks, identity/membership/tenant security, Gateway/testing/Postman, Kubernetes preparation, and architecture decisions. Foundations were consolidated rather than copied into every new chapter. Service READMEs remain historically scoped; this task only changes learning notes.

## Historical corrections worth remembering

- Payment creation already returned **202**, not 201, in the first commit. Membership creation returns 201.
- Placeholder classes in a commit are not a working feature; follow the actual implementation diff.
- Ledger foundations and Kafka integration arrived in one recorded commit, even though development may have happened in smaller local steps. That finer sequence is unknown.
- Merchant controller existence does not imply authorization permits that route today.
- Earlier fail-closed Payment denial was intentional staging, superseded by Slice 4's two owned operations.
- Notification implemented/tested code is separate from deferred local deployment and missing live webhook outcome.
- Framework versions in current POMs are current facts; no unrecorded version migration is invented.

## Reproduce history inspection safely

```sh
git log --reverse --format='%h %ad %s' --date=short
git show --stat 166e2be
git show a49cb7b -- services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentService.java
git show 00cbc3a -- services/payment-service/src/main/java/com/innocodes/payflow/payment/service/PaymentResultService.java
git diff -- services/transaction-processor/pom.xml
git status --short
```

No checkout/reset, history rewrite, database query or container change is necessary to understand these records. Unknowns: pre-Git setup, exact historical local build environments, and unrecorded GUI login clicks. This recovery does not claim to recover them.
