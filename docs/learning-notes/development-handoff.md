# PayFlow current development handoff

Updated 2026-11-16 after Milestone 5C's passed single-payment audit and Milestone 5D
commit preparation. HEAD remains b32244f. Kubernetes source and chapters15–24 are
uncommitted; do not stage/commit/push until the reviewed list is approved.

## Current observed state

Docker context desktop-linux; kubectl context docker-desktop; namespace payflow;
node desktop-control-plane Ready, Kubernetes v1.36.1. All five Deployments run exactly
one Ready Pod from imported :local images with imagePullPolicy Never. Exact-image
command-overridden preflights succeeded without executing Java. No host Java services
were running at activation/audit. No Notification or HPA is deployed.

| Service | Cluster HTTP | Responsibility |
| --- | --- | --- |
| api-gateway | 8080 | Public JWT validation and exact Payment routes |
| merchant-service | 8086 | Payment machine-token membership resolver; default webhook secret adapter unavailable |
| payment-service | 8081 | Authenticated merchant-owned API, initiated outbox and terminal result consumer |
| transaction-processor | none | Simulated processing, result outbox; no Service/HTTP probes |
| ledger-service | 8083 | Result receipts and balanced capture journals |

Gateway upstream: http://payment-service:8081. Payment Merchant URL:
http://merchant-service:8086. PostgreSQL: host.docker.internal:5432 with separate
existing service database names. Kafka bootstrap/advertised endpoint: kafka:29092.
Secret backend-local exists with database-username/database-password and
payment-service-client-secret. No Secret values are in manifests or notes.
Issuer remains http://localhost:8180/realms/payflow; Pod JWKS/token transport uses
host.docker.internal:8180. Machine issuance/Merchant resolution passed in Payment Pod.

## One approved payment, complete

Payment 8810ac87-1143-4c9d-a100-8b42f319c577, reference K8S-E2E-20261116-001,
merchant MER-DEV-MEMBERSHIP-001, NGN 10. User reported initial PENDING from Postman.
Read-only audit observed SUCCESSFUL, one idempotency record, both outboxes PUBLISHED,
one Processor result, matching consumer receipts and one POSTED PAYMENT_CAPTURE journal.
Debit NGN 10 account1001, credit NGN 10 account2001, difference zero, exactly two lines.
All three consumer groups lag zero; no duplicate persisted processing/journal.
See [chapter24](24-single-payment-e2e-verification.md) for exact SQL, IDs and timestamps.
No extra payment or replay was sent by Codex. Do not repeat this test as setup.

No per-payment success lines exist in inspected logs; correlation relies on durable
records and timestamps. Authenticated human GET for this new payment was left to
Postman; do not present SQL results as a captured authenticated API GET.

## Infrastructure and critical limitations

Existing application PostgreSQL/Kafka were never restarted/recreated by these tasks.
After the Mac restart, only the two existing identity containers were explicitly
started (DB readiness first), preserving the named volume, realm/users/clients.
Keycloak import logged existing realm skipped. Only the missing socat bridge was
recreated; Kafka Service/kafka remained unchanged. Read-only Kafka metadata/reconnect
checks passed 4/4. Exact recovery and IDs/start times are in chapter20.

Kafka active logDir /tmp/kafka-logs is still outside expected named-volume mount
/var/lib/kafka/data. Never recreate/restart broker as incidental setup; durable storage
requires separately reviewed preservation work. Bridge --rm/no restart means it may
vanish after Desktop/host restarts. Verify it before assuming Kafka is broken.

Payment/Processor outbox polling has no cross-instance claims. Keep ONE active publisher
each across hosts/Pods, and Merchant at one in this local deployment. Recreate avoids
ordinary rollout overlap but is not fencing against failed nodes/force deletion.
Never force-delete a publisher Pod and assume it stopped. No Payment/Processor HPA.

Default root health is the allowed HTTP probe path; TCP liveness avoids dependency-
outage restart loops. Processor Running/Ready alone does not prove worker readiness:
use startup/assignment logs, group lag and database evidence. Resource budgets are
initial, not throughput evidence. Shared DB Secret and local :local tags are development
choices, not production IAM/immutable registry/secret-manager guarantees.

## Resume and review boundary

Read [final review](25-kubernetes-final-review.md) before staging. It enumerates each
allowed file and every excluded IDE/AGENTS/frontend/Postman/root-handoff change.
Index is empty unless the user subsequently approved staging; inspect it again.
No broad git add ., git add -A or directory-wide docs staging.

Read-only resume:

```sh
git status --short --untracked-files=all
git diff --cached --name-only
kubectl --context docker-desktop -n payflow get deployments,pods,services,hpa
```

Private Postman GET uses http://localhost:18080 (restart only the loopback port-forward
if needed). Never print tokens or use machine/admin tokens for human Payment routes.
Metrics Server/Gateway-only HPA/bounded authenticated GET k6 are possible next work,
but are not approved by this commit-preparation milestone. Notification, frontend,
provider settlement, cloud deployment and unrelated features remain out of scope.
