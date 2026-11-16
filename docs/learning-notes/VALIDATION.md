# Documentation validation and coverage record

> Current review: the original recovery results below are historical. Chapters15–24
> subsequently document image/network preparation, identity recovery, Secret
> provisioning, five application Deployments and the one successful NGN 10 payment.
> See [Milestone 5D final review](25-kubernetes-final-review.md) for current validation,
> exact proposed staging scope and remaining limitations. No new commit is approved.


Recovery date: 2026-11-15. Source baseline: HEAD d01c43d plus existing uncommitted containerization. Only docs/learning-notes/ is writable scope for this task. This file records documentation validation, not a fresh application test run, live realm audit, or Kubernetes deployment.

## Coverage matrix

| Topic | Recovered note | Evidence / completion boundary |
| --- | --- | --- |
| History and sequence | [00-development-history-and-audit.md](00-development-history-and-audit.md) | All23 reachable commits; local work separately dated |
| Java 21 / types / annotations | [02-java-fundamentals.md](02-java-fundamentals.md) | Actual DTO/entity/interface/status examples |
| Environment / service architecture | [01-development-environment.md](01-development-environment.md) | Current modules, ports, infrastructure and safe boundaries |
| Spring Boot / DI / MVC / filters | [03-spring-boot-fundamentals.md](03-spring-boot-fundamentals.md) | Current entry points, merchant boundary and proxy behavior |
| Maven reactor / scopes / packaging | [04-maven-and-dependency-management.md](04-maven-and-dependency-management.md) | Previously empty chapter recovered; actual Processor fix |
| REST / validation / error status | [08-payments-transactions-and-idempotency.md](08-payments-transactions-and-idempotency.md) | Actual DTO and two owned Payment routes |
| PostgreSQL / Liquibase / constraints | [06-postgresql-and-relational-databases.md](06-postgresql-and-relational-databases.md) | Five schemas, exact migration links, safe SELECT |
| JPA / Hibernate / repositories | [07-jpa-hibernate-and-spring-data.md](07-jpa-hibernate-and-spring-data.md) | Actual lock query, dirty checking and optimistic versions |
| Payments / status / atomic transactions | [08-payments-transactions-and-idempotency.md](08-payments-transactions-and-idempotency.md) | Implemented/tested; no external provider |
| Idempotency / hashing / conflicts | [08-payments-transactions-and-idempotency.md](08-payments-transactions-and-idempotency.md) | Replay/current-state behavior and hash-boundary debt |
| Kafka / contracts / groups / recovery | [09-kafka-outbox-and-processing.md](09-kafka-outbox-and-processing.md) | Actual contracts/topic topology and acknowledgement boundaries |
| Outbox publication / concurrent safety | [09-kafka-outbox-and-processing.md](09-kafka-outbox-and-processing.md) | Implemented at-least-once; Payment/Processor claims unsafe |
| Processor / success / decline | [09-kafka-outbox-and-processing.md](09-kafka-outbox-and-processing.md) | Deterministic simulator; no dedicated tests; pipeline coverage |
| Ledger / accounting / duplicate events | [10-ledger-and-webhooks.md](10-ledger-and-webhooks.md) | Implemented/tested/live journal trace |
| Notification / signatures / delivery | [10-ledger-and-webhooks.md](10-ledger-and-webhooks.md) | Implemented/tested in isolated fixtures; local runtime deferred |
| Webhook config / key lifecycle | [10-ledger-and-webhooks.md](10-ledger-and-webhooks.md) | Merchant-owned versioned projection/leases and production secret-store gap |
| Keycloak / registration / identity | [11-identity-and-tenant-security.md](11-identity-and-tenant-security.md) | Committed realm versus dated live repairs; no self-service registration |
| OAuth2 / OIDC / JWT / JWKS | [11-identity-and-tenant-security.md](11-identity-and-tenant-security.md) | Signature/issuer/audience/time/type and exact client capabilities |
| Machine-to-machine authentication | [11-identity-and-tenant-security.md](11-identity-and-tenant-security.md) | Existing client-credentials resolver boundary; fail-closed dependency |
| Merchant lifecycle / membership / audit | [11-identity-and-tenant-security.md](11-identity-and-tenant-security.md) | Platform administration, exact principal binding, append-only caveat |
| Tenant isolation / revocation | [11-identity-and-tenant-security.md](11-identity-and-tenant-security.md) | Active resolution each request; known in-flight revocation window |
| Gateway routing / transport / security | [12-gateway-testing-and-postman.md](12-gateway-testing-and-postman.md) | Two routes, header stripping, JWT checks,502/504; no extra features |
| Unit/integration / Testcontainers | [12-gateway-testing-and-postman.md](12-gateway-testing-and-postman.md) | Historical102/124/107 versus current357 scope/date |
| Postman PKCE / lifecycle / replay | [12-gateway-testing-and-postman.md](12-gateway-testing-and-postman.md) | Actual collection, user confirmation and dated DB/Kafka evidence |
| Docker Compose / preservation | [05-docker-and-containerization.md](05-docker-and-containerization.md) | Infrastructure preserved; active Kafka path warning |
| Dockerfiles / images / cache / user | [05-docker-and-containerization.md](05-docker-and-containerization.md) | Five builds inspected; no application image started |
| Kubernetes / Mac / cloud comparison | [13-kubernetes-preparation.md](13-kubernetes-preparation.md) | Cluster Ready user-confirmed; application deployment not completed |
| Networking / issuer / probes / HPA | [13-kubernetes-preparation.md](13-kubernetes-preparation.md) | Explicit blockers; Metrics Server/k6/HPA planned only |
| 18 architectural decisions / tradeoffs | [14-architecture-decisions.md](14-architecture-decisions.md) | Inferred rationale distinguished from recorded historical intent |

## Validation method

- Enumerated all 23 commits from initial 166e2be through d01c43d; inspected changed-file lists and relevant implementation diffs, current code/config/migrations/tests and milestone guides.
- Re-read all eight pre-existing learning-note files. Replaced stale/inaccurate content while retaining the numbered subject structure; filled the empty Maven chapter.
- Generated code excerpts directly from repository source. Each `excerpt` marker identifies source path and inclusive line range; validation compares its fenced text byte-for-text (line-ending normalized) with that source range.
- Checked Markdown relative links, source paths, Java class/method references, HTTP mappings and security matchers, migration/table inventory, local Postman assets and blank captures.
- Reconciled recorded test totals using existing Surefire XML and preceding containerization log; historical 102/124/107 counts remain attributed to their own commands/revisions.
- Scanned notes for JWT/private-key patterns, credential assignment values, trailing whitespace and unbalanced code fences. No private .env file was read for this recovery.
- Compared the 301 retained baseline file hashes outside this directory (the original listing output was truncated, so this is not claimed as an exhaustive all-file hash proof), inspected Git status/diff scope, and ran git diff --check plus explicit ignored-note checks. Git ignores this directory, so git diff alone is insufficient.

Final checks passed; results are recorded below.

## Evidence limits and remaining documentation gaps

1. Original pre-Git environment steps and exact decision conversations are unknown. The first commit already contains scaffolding and working Payment persistence.
2. Earlier test totals come from dated milestone documents; the latest 357 has current retained XML/log corroboration. No new tests ran here.
3. Live Postman checks and payment/replay traces were recorded in the earlier session. This recovery did not requery DB/Kafka, authenticate, or inspect current realm drift; GUI click details and independently retained HTTP response files are not available.
4. The Gateway/Postman README outside this directory still has its preparation-time 'GUI not executed' statement. Chapter12 distinguishes that historical preparation claim from later user-confirmed live checks; external documents were preserved, not silently rewritten.
5. Infrastructure live state changes over time. Kafka offsets/logDir observations and Notification migration/lag are dated evidence. ClusterReady/namespace are user-confirmed, not re-probed here.
6. Five images are built/inspected, but runtime health/networking and Kubernetes E2E remain unverified. No new Deployment, Metrics Server, k6 or HPA result exists to document.
7. The original recovery left learning notes Git-ignored. The subsequent user-approved milestone review removes only the root learning-notes rule and stages the 18 documents; commit/push remain unapproved.

## Remaining engineering debt, not implemented by recovery

- Atomic safe Payment/Processor outbox claims and concurrent/crash tests; non-overlapping migration/updates until fixed.
- Kafka active-data preservation and advertised-listener access without broker replacement.
- Pod reachability to DB/JWKS/token endpoints with canonical issuer preserved.
- Explicit approved probes/resources/secrets and controlled host-to-cluster application handover.
- Local Notification migration/configuration/deployment, production secret manager, webhook operations/retention/redrive.
- Self-service merchant onboarding/first-owner approval and broader membership model if required.
- Payment DTO amount range/scale alignment with Ledger; canonical hash delimiter/framing review.
- Production IAM/TLS/network policy/backups/metrics/traces and real provider settlement/reconciliation.

## Git review separation

Existing containerization changes remain exactly seven files: root .dockerignore, five active-service Dockerfiles, Processor POM. Documentation recovery changes 18 Markdown files inside the originally ignored learning-note directory. Existing IDE/AGENTS changes and untracked docs/frontend content are outside scope and preserved. No staging, commit, push or deployment occurred.

## Final executed consistency results

| Check | Result |
| --- | --- |
| Learning-note documents | 18 Markdown files: 8 existing updated, 10 new |
| Local Markdown/source links | 168 resolved; no missing targets |
| Exact repository excerpts | 45 matched cited source line ranges |
| Repository-qualified method mentions | 28 checked against current Java source; no missing methods |
| Chronology | All 23 reachable commits represented, initial 166e2be through d01c43d |
| API/security | Payment controller, two Gateway routes, deny-all matchers, Merchant catalog/membership/resolver routes checked |
| Realm source | Portal public/code flow, password grants disabled, registration disabled, callback 8181 verified in committed JSON; live realm not queried |
| Schema inventory | Payment 4, Processor 2, Ledger 4, Merchant 6, Notification 4 tables matched actual migrations |
| Test evidence | Existing Surefire XML totals 357 / 0 failures / 0 errors / 0 skips; preceding log BUILD SUCCESS |
| Image build evidence | All five prior build logs contain BUILD SUCCESS; Dockerfiles/plugin/digests inspected, not rebuilt |
| Postman templates | JSON parses; captured payment ID/body/key blank; no exported token |
| Whitespace/fences/credential-pattern scan | Passed all 18 files; no JWT/private-key/development-password patterns |
| Out-of-scope integrity | 301 available baseline hashes unchanged; no outside files written by recovery; existing Git status scope unchanged |
| git diff --check | Passed; ignored learning-note whitespace checked separately |

No application tests/builds/live requests were executed for this documentation task. These results validate documentation consistency against existing evidence, not production readiness or a newly deployed system. All changes await review; no stage/commit/push.

## Subsequent milestone staging review

The user authorized tracking and staging the notes. The root `.gitignore` learning-notes exclusion and its obsolete personal-notes comment were removed; `.git/info/exclude` has no active rules, no core.excludesFile is configured, and the default global Git ignore file is absent. All other repository ignore rules remain intact. The approved staged scope is these 18 documents, the seven existing containerization files, and `.gitignore`. No force-add, application execution, infrastructure change, commit or push is authorized by this staging review.

## 2026-11-16 preparation follow-up

The original 18-document recovery and 26-file milestone are committed/pushed as b32244f. A nineteenth chapter now records five imported/verified ARM64 CRI images, one restricted diagnostic Pod and its actual output: 13 top-level probes (8 pass, 5 fail), including three expected missing Service DNS names, failed direct Kafka INTERNAL access, and a nested external advertised-localhost failure. PostgreSQL passed TCP/protocol only; Keycloak passed public discovery/JWKS, not authenticated token issuance. Both temporary Pods were cleaned up. No application workloads/Services/EndpointSlices/Secrets were created and no existing dependencies restarted. Current note changes await review and are not committed. Detailed evidence, exact Pod configuration and limitations are in [chapter15](15-kubernetes-image-import-and-network-diagnostics.md).

Preparation documentation checks passed: 19 notes, 174 resolved local links, 45 exact existing source excerpts, valid captured JSON output, clean whitespace/fences and no JWT/private-key/development-password patterns. Ruby’s installed YAML parser verified that chapter15’s YAML reconstructs the exact submitted Pod JSON including its complete Python command. No application test/build was rerun. git diff --check passed; no files were staged.

## Kafka networking Milestone 2 — 2026-11-16

Added only three Kafka networking source files (guarded helper start script, ExternalName Service YAML, metadata-only Python probe) and chapter16. One new non-root Docker bridge and Service/kafka remain intentionally. Restricted Pod payflow-kafka-readiness exited0 with 4/4 checks passing, including actual metadata reconnect to advertised kafka:29092, and was deleted. Original dependency IDs/start times were checked unchanged; /tmp/kafka-logs remains the active directory. No application Deployment, EndpointSlice or Secret was created, no data/topic/offset changed and no commit/push occurred. Prior preparation failures in chapter15 remain dated evidence, superseded only for the tested new path. See [full current evidence](16-kafka-networking-bridge.md).

Milestone 2 final checks passed: 20 notes, 182 local links, 48 exact source excerpts including all three operational files, shell syntax, Python AST, ExternalName YAML assertions, recorded 4/4 result, whitespace and credential-pattern scan. No Maven/application tests were run for this Kafka-only task. No files staged.

## Gateway-only Milestone 3 — 2026-11-16

Created only Deployment/api-gateway and Service/api-gateway from two locally/client/server-validated manifests. One cached ARM64 image runs with pull policy Never, UID 10001, read-only root and ephemeral tmp. Rollout 1/1 Ready, zero restarts; Service endpoint, root health, existing host Payment health and public JWKS reachable from the actual Pod. Seven read-only health/denial GETs returned expected 200/401 statuses. Startup had a transient connection-refused probe event before Tomcat opened; it recovered without restart. Authenticated Payment GET remains explicitly unverified pending existing private Postman PKCE login; no tokens were exported/logged and no payment was created. Original dependency IDs/start times and host Java PIDs remain unchanged. Full evidence/manifests are in [chapter17](17-gateway-kubernetes-deployment.md). Nothing staged/committed/pushed.

Gateway Milestone 3 consistency checks passed: 21 learning notes, 193 local links, 50 exact source excerpts, local YAML parsing plus client/server dry runs, image/replica/issuer/audience/upstream/probe/Service assertions, whitespace and credential-pattern scans. git diff --check passed. No application code or existing infrastructure configuration changed; nothing staged. Authenticated read-only proxy verification remains pending private user login and is not counted as passed.
