# PayFlow current development handoff

Updated 2026-11-15 after documentation recovery. This replaces the stale Slice3-in-progress handoff; the historical sequence is preserved in [chapter00](00-development-history-and-audit.md), not treated as current work.

## Committed baseline and completed work

HEAD is d01c43d (authenticated Gateway Payment routing). Membership administration is committed at 85445ae, lifecycle integration at c9b5661, tenant ownership at c3d8099, Gateway foundation at bf589bc. The complete 23-commit history is indexed in chapter00. Earlier status saying 'tenant authorization not implemented / Payment denied' is superseded.

Implemented/tested: payment create/read with canonical idempotency, transaction/outbox, Kafka/Processor outcomes, Payment terminal result, Ledger, durable signed webhook code/config projection, strict JWT security, platform membership administration/audit, Merchant resolver, portal tenant isolation and Gateway forwarding. Latest user confirmed live Postman creation/retrieval/replay/conflict/auth/validation. Dated concrete payment/event/journal evidence is in [chapter12](12-gateway-testing-and-postman.md).

## Uncommitted containerization: exactly seven files

```text
.dockerignore
services/api-gateway/Dockerfile
services/merchant-service/Dockerfile
services/payment-service/Dockerfile
services/transaction-processor/Dockerfile
services/transaction-processor/pom.xml
services/ledger-service/Dockerfile
```

All five :local images built/inspected ARM64, UID/GID 10001, java -jar entrypoint, read-only JAR. Processor has no HTTP port. Focused reactor 357 tests passed, zero failures/errors/skips; no dedicated Processor tests. No newly built application image has run and no PayFlow Kubernetes Deployment has been created. [Docker chapter](05-docker-and-containerization.md) contains sizes, Dockerfile interpretation and exact commands.

## Documentation versus other existing changes

Only files under docs/learning-notes/ were modified in recovery. The seven packaging files, existing .idea/compiler.xml, .idea/encodings.xml, AGENTS.md, untracked docs/ and frontend/ were preserved. The recovery originally preserved the learning-note ignore rule. The subsequent approved review removed only that root rule and stages these notes with the seven packaging files; no force-add is needed. Review the staged diff. Commit/push still await approval.

## Environment and blockers

- User confirms Docker Desktop Kubernetes v1.36.1 Ready and namespace payflow exists. Cluster readiness is not application deployment.
- Keep existing Compose PostgreSQL, Kafka and Keycloak untouched. Kafka active /tmp/kafka-logs is outside named-volume /var/lib/kafka/data. Do not recreate/restart it while solving networking.
- Pod localhost is not host localhost. Kafka external advertised localhost:9092 needs a safe reachable metadata/listener design; host.docker.internal bootstrap alone does not fix it.
- Preserve issuer http://localhost:8180/realms/payflow while configuring reachable JWKS/token transport URLs. Keycloak is host-loopback published; Pod reachability is unverified. Never weaken issuer/audience validation or reimport the realm.
- Payment/Processor have unsafe concurrent outbox polling. One active publisher each, across old host/new cluster processes and rollout overlap. No HPA for those services yet.
- Notification remains runtime-deferred; local migration002 was previously unapplied. Tests prove implementation in disposable infrastructure, not local delivery readiness.
- Dedicated probe endpoints are security-denied; Processor has no HTTP server. Runtime probes and resource budgets need approved deployment implementation.

## Next milestone proposal, awaiting review/approval

Resolve safe dependency connectivity/preservation; create minimal manifests for the five application images with private runtime secrets and controlled single-publisher handover; prove one authenticated cluster payment and balanced journal. Then validate Metrics Server and demonstrate Gateway-only HPA with bounded k6 GET traffic through a load-balanced in-cluster Service. See [chapter13](13-kubernetes-preparation.md). Do not deploy, run application images, migrate data or start another milestone just because documentation is complete.

## Safe resume inspection

```sh
git status --short
git log -5 --oneline
git diff -- services/transaction-processor/pom.xml
```

Read the learning-note [index](README.md) and [validation record](VALIDATION.md) first. No credentials or tokens need to be printed to resume. Do not repeat completed live payment tests or run destructive infrastructure commands as setup.
