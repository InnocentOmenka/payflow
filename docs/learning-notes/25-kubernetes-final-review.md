# 25 — Milestone 5D: final Kubernetes review and proposed commit

Reviewed 2026-11-16 against b32244f (also current HEAD). No staging, commit or push
performed. Index is empty. No runtime apply/scale/restart, payment write, Kafka
produce/fetch/offset change, Notification or HPA deployment occurred in this review.
All paths below are explicit: do not use git add ., git add -A, or broad docs staging.

## Outcome and scope

Ready for user review of **28 files**: 12 new Kubernetes infrastructure files,
10 historical/new evidence chapters15–24, this final review chapter, and five existing
learning-note updates. Net baseline comparison has 23 added paths and five modified
paths; no tracked deletions. Processor service.yaml was removed before ever being
tracked, so it is not a baseline deletion and must not be staged.

The one approved NGN 10 payment 8810ac87-1143-4c9d-a100-8b42f319c577 passed the read-only
audit: SUCCESSFUL, one published initiated event, one Processor result and published
result event, one POSTED capture journal with debit1001=10/credit2001=10, no duplicate
persisted outcome, lag zero. Chapter24 has full evidence/queries and careful limits:
initial PENDING user-reported, authenticated GET not captured by Codex, no per-payment
success log, no claim of exactly-once Kafka delivery or production throughput.

## Actual configuration review

| Item | Reviewed setting/result |
| --- | --- |
| Five Deployments | replicas 1, Recreate, correct selectors and current live readyReplicas 1 |
| Images | exact payflow-<service>:local, Never; all five imported and four fresh non-Java preflights recorded in chapter23 |
| Resource requests, each | 250m CPU, 384Mi memory, 64Mi ephemeral storage |
| Resource limits, each | CPU 1, 768Mi memory, 128Mi ephemeral storage |
| JVM | MaxRAMPercentage 65; remaining memory for nonheap/native, not a measured capacity guarantee |
| HTTP probes | Gateway/Merchant/Payment/Ledger root /actuator/health startup/readiness, TCP liveness |
| Startup allowance | Gateway 30x2s, backends 90x2s; actual startup succeeded within allowance |
| Worker | Processor no HTTP port, probes or Service; readiness checked through startup/assignment/DB evidence |
| Security | UID/GID10001 nonroot, RuntimeDefault seccomp, read-only root, no privilege escalation, drop ALL capabilities, no service-account token |
| Writable storage | bounded /tmp emptyDir 64Mi; no DB persistence placed in Pod storage |
| HTTP Services | Four ClusterIP Services, ports 8080/8086/8081/8083, selectors and named targets match |
| Kafka | kafka:29092 bootstrap, ExternalName host.docker.internal, socat helper supplies TCP transport |
| JWT | canonical issuer localhost:8180/realms/payflow, reachable JWKS host.docker.internal:8180, existing audiences retained |
| Secret references | backend-local database-username/password required for four backends; payment-service-client-secret required by Payment; no values in source |
| Gateway upstream | http://payment-service:8081; Payment Merchant resolver http://merchant-service:8086 |
| Publisher safety | Payment/Processor and Merchant one replica; host absence verified in activation/audit; no HPA |

Recreate is not leader election or fencing; force deletion, uncertain node termination,
manual scaling and host restarts can still violate publisher exclusivity. Source does
not claim it prevents those situations. Required Secret refs reject missing keys but
not blank values; private nonempty/credential validation is recorded in chapter22.
Merchant's default unavailable webhook adapter supports authorization, not local
secret provisioning. CPU/memory budgets and TCP liveness are basic local choices.

## Tests/checks actually executed in this review

- git diff --check; explicit candidate whitespace checks include untracked files.
- **10/10 client and 10/10 API-server dry runs** using kubectl apply --dry-run=client
  and --dry-run=server -f <each YAML> -o json. No persisted changes.
- Five Deployment assertions for replicas/strategy/image/Never/security/resources/
  Secret/environment/probe settings. Compared live image, policy, env, resources and
  desired/ready counts with source: all match.
- Four Service selector/named-port checks; Processor Service absence asserted.
- kubectl get hpa: none in payflow.
- sh -n start-bridge.sh; Python ast.parse of kafka-readiness.py: passed.
- **Six offline Kafka protocol scenarios:** metadata success plus distinct advertised
  reconnect; reject topic error, wrong correlation ID, truncated response, unexpected
  advertised host and reconnect failure. Fake sockets asserted Metadata API3/v8 and
  disabled auto-create flags; no broker contacted by these tests.
- Candidate sensitive-pattern scan plus exact matching against privately read existing
  identity/database credentials: zero findings. Only results/names displayed.
- Index empty; HEAD equals b32244f; private local env file ignored/untracked and no
  kubeconfig path tracked. No new commit exists containing these changes.
- Candidate check: 28 files, 97 local links, clean whitespace/fences and seven current
  exact-source excerpts. All 49 precise current excerpts across all notes and all
  eight final chapter23 manifests match source. Chapter17's
  old upstream excerpt explicitly marked historical rather than falsely current.

No Maven/Testcontainers run was needed for manifest/docs-only changes. Those tests
would not prove these runtime settings and can start disposable dependencies; existing
Java source is unchanged. Historical 357 tests remain attributed to b32244f packaging,
not claimed as rerun here. Live payment evidence is the chapter24 audit, not a new POST.

## Documentation corrections and meaningful diffs

- chapter05: packaging is committed in b32244f; links subsequent image import.
- chapter13: replaced stale Gateway-only current state with five active applications,
  deployed Service URLs, actual 384Mi/768Mi budgets and tested DB/machine auth. Phases
  1–3 complete; Metrics Server/Gateway HPA/k6 remain unapproved future work.
- index: added chapters15–25 and replaced Gateway-only summary with final observed
  payment result and explicit storage/publisher/security/GET limitations.
- handoff: replaced stale Gateway-only instructions with current Service map, Secret
  key names, audited payment, restart boundaries and safe next-review scope.
- VALIDATION: original recovery counts remain historical; prominent current-review
  pointer prevents old 18/19-note counts being read as current evidence.
- chapters15/16: marked historical milestones; initial network failures, broker
  storage warning and original bridge evidence remain unchanged.
- chapter17: historical host-Payment YAML retained, source-excerpt marker corrected;
  records later user-reported authenticated existing-payment GET separately from
  Codex capture. Current Kubernetes upstream is in chapter23/source.
- chapter18: retained zero-replica preparation/invalid worker snapshot with correction
  notice; fixed claim that required Secret refs reject empty values.
- chapters19–22: preserve environment-access failure, safe existing-identity recovery,
  Python Never lookup failure and successful pinned IfNotPresent diagnostic, missing
  Secret stop and subsequent secure stdin provisioning. These are historical stages,
  not unresolved current backend/image/Secret failures.
- chapter23: final applied configuration, four successful app Never preflights,
  sequential singleton activation, machine auth, cutover, warning/worker caveats.
- chapter24: exact one-payment SQL/cardinality/accounting/log/lag audit and no extra
  payment or authenticated-GET claim. Every stage is supported by recorded evidence.

All new infrastructure files are full additions relative to b32244f. Complete final
application YAML is in chapter23 and source; bridge script/metadata client and DNS
Service are in chapter16. Full review-only patch is available at
/private/tmp/payflow-kubernetes-review.patch; it contains only proposed allowed paths.

## Blockers and recommendations

No configuration/test/secret-content blocker found in the proposed scope. Approval
of the exact list remains the commit gate. Recommendations, not implemented here:

1. Separately plan preservation of Kafka /tmp/kafka-logs before broker recreation or
   unsafe lifecycle work. Working bridge does not repair the named-volume mismatch.
2. Keep bridge availability/recovery checks after Desktop restart. It is --rm with
   no automatic restart; do not restart Kafka to fix a missing helper.
3. Keep Payment/Processor singletons until atomic claims/fencing and crash/concurrency
   tests are designed. Merchant is also deliberately singleton here.
4. Local :local tags/Never require the right node cache; not a portable registry
   deployment. Initial resource limits and simple liveness need measured follow-up.
5. Protect excluded private Postman artifacts from accidental broad staging. Any
   future .gitignore change or credential cleanup should be separately reviewed;
   no private/unrelated files were deleted or moved by this review.
6. Human authenticated GET for the new payment can still be performed privately in
   Postman. Existing successful POST and durable SQL audit do not substitute for a
   separately observed GET. Notification/HPA/k6 remain outside this milestone.

## Explicit proposed staging list

A = added versus b32244f; M = modified versus b32244f. This is a proposal only.

| Status | Exact path |
| --- | --- |
| M | docs/learning-notes/05-docker-and-containerization.md |
| M | docs/learning-notes/13-kubernetes-preparation.md |
| A | docs/learning-notes/15-kubernetes-image-import-and-network-diagnostics.md |
| A | docs/learning-notes/16-kafka-networking-bridge.md |
| A | docs/learning-notes/17-gateway-kubernetes-deployment.md |
| A | docs/learning-notes/18-backend-kubernetes-handover.md |
| A | docs/learning-notes/19-post-restart-milestone-4-review.md |
| A | docs/learning-notes/20-safe-infrastructure-recovery.md |
| A | docs/learning-notes/21-controlled-activation-secret-gate.md |
| A | docs/learning-notes/22-secure-backend-secret-provisioning.md |
| A | docs/learning-notes/23-controlled-backend-activation.md |
| A | docs/learning-notes/24-single-payment-e2e-verification.md |
| A | docs/learning-notes/25-kubernetes-final-review.md |
| M | docs/learning-notes/README.md |
| M | docs/learning-notes/VALIDATION.md |
| M | docs/learning-notes/development-handoff.md |
| A | infra/kubernetes/api-gateway/deployment.yaml |
| A | infra/kubernetes/api-gateway/service.yaml |
| A | infra/kubernetes/kafka-networking/kafka-readiness.py |
| A | infra/kubernetes/kafka-networking/kafka-service.yaml |
| A | infra/kubernetes/kafka-networking/start-bridge.sh |
| A | infra/kubernetes/ledger-service/deployment.yaml |
| A | infra/kubernetes/ledger-service/service.yaml |
| A | infra/kubernetes/merchant-service/deployment.yaml |
| A | infra/kubernetes/merchant-service/service.yaml |
| A | infra/kubernetes/payment-service/deployment.yaml |
| A | infra/kubernetes/payment-service/service.yaml |
| A | infra/kubernetes/transaction-processor/deployment.yaml |

After user approval, stage each listed path explicitly (one git add -- <path> per
line is safest); verify git diff --cached --name-only equals this allowlist exactly,
rerun secret/whitespace checks against staged blobs, and review the cached diff.
Do not commit as part of staging unless separately approved. No staging command
was executed by Milestone 5D.

Proposed semantic commit message:

```text
feat(k8s): deploy local backend services and verify payment lifecycle

Add singleton backend manifests, Gateway service routing and the additive Kafka
bridge diagnostics. Document restart recovery, private Secret provisioning and
one successful NGN 10 payment with a balanced Ledger journal.
```

## Every excluded working-tree path

These paths are outside the proposed commit. Status is the actual Git status when
review began. Tracked edits and untracked content remain intact. Private Postman
contents are deliberately not printed. Root docs/development-handoff.md is a stale
separate handoff, excluded in favor of the reviewed learning-notes handoff.

| Status | Excluded path |
| --- | --- |
| M | .idea/compiler.xml |
| M | .idea/encodings.xml |
| M | AGENTS.md |
| ?? | docs/development-handoff.md |
| ?? | docs/postman/gateway-payment/.postman/resources.yaml |
| ?? | docs/postman/gateway-payment/README.md |
| ?? | docs/postman/gateway-payment/gateway-payment.postman_collection.json |
| ?? | docs/postman/gateway-payment/local.postman_environment.json |
| ?? | docs/postman/gateway-payment/postman/collections/New Collection/.resources/definition.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/.resources/definition.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/00 Gateway health - no authentication.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/A - One payment and idempotent replay/.resources/definition.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/A - One payment and idempotent replay/01 Create ONE new payment.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/A - One payment and idempotent replay/02 Retrieve captured payment.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/A - One payment and idempotent replay/03 Repeat SAME key and SAME body.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/A - One payment and idempotent replay/04 Verify terminal SUCCESSFUL.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/B - Rejected requests (no new payments expected)/.resources/definition.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/B - Rejected requests (no new payments expected)/05 Anonymous create - 401.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/B - Rejected requests (no new payments expected)/06 Unauthorized merchant - 403.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/B - Rejected requests (no new payments expected)/07 Unknown payment - 404.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/B - Rejected requests (no new payments expected)/08 Invalid amount - 400.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/B - Rejected requests (no new payments expected)/09 Unsupported currency - 400.request.yaml |
| ?? | docs/postman/gateway-payment/postman/collections/PayFlow - Gateway Payment Hands-on/B - Rejected requests (no new payments expected)/10 SAME key with CHANGED body - 409.request.yaml |
| ?? | docs/postman/gateway-payment/postman/environments/PayFlow Gateway - LOCAL private values.environment.yaml |
| ?? | docs/postman/gateway-payment/postman/globals/workspace.globals.yaml |
| ?? | frontend/.gitignore |
| ?? | frontend/README.md |
| ?? | frontend/eslint.config.js |
| ?? | frontend/index.html |
| ?? | frontend/package-lock.json |
| ?? | frontend/package.json |
| ?? | frontend/public/favicon.svg |
| ?? | frontend/public/icons.svg |
| ?? | frontend/src/App.css |
| ?? | frontend/src/App.tsx |
| ?? | frontend/src/assets/hero.png |
| ?? | frontend/src/assets/react.svg |
| ?? | frontend/src/assets/vite.svg |
| ?? | frontend/src/components/dashboard/SummaryCard.tsx |
| ?? | frontend/src/components/payments/TransactionTable.tsx |
| ?? | frontend/src/index.css |
| ?? | frontend/src/layouts/DashboardLayout.tsx |
| ?? | frontend/src/main.tsx |
| ?? | frontend/tsconfig.app.json |
| ?? | frontend/tsconfig.json |
| ?? | frontend/tsconfig.node.json |
| ?? | frontend/vite.config.ts |

Excluded tracked diff meaning: .idea/compiler.xml adds shared module annotation-
processor/compiler settings; .idea/encodings.xml adds shared module encoding paths;
AGENTS.md adds the user's autonomous milestone rules. None belongs to this deployment
commit. Entire frontend and Postman workspace/template/private trees remain excluded.

Milestone 5D changed documentation only: chapters13,15,16,17,18, README, VALIDATION,
current handoff and this new review. Other candidate infra/evidence files pre-existed
this review and are included for the requested baseline-to-current assessment.
Nothing staged, committed, pushed or deployed. Stop for exact-list approval.
