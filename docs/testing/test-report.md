# Verification report — 2026-11-19

> **Current state (2026-12-21):** after the old payment services were removed,
> `mvn -B -ntp verify` runs 126 Java tests (security 24, traffic 4, gateway 51,
> wallet 47), the AI service 108 (1 skipped), all passing; the local end-to-end
> smoke run passed 11/11 against realm `payflow`. The rest of this report is the
> November record and still mentions the old services and `payflow2`.

Environment: macOS ARM64, Java21.0.12, Maven3.9.16, Boot4.1.2 / Cloud2025.1.4.
Docker Desktop29.7.2,8 allocated CPUs,8321798144 bytes allocated memory;
Kubernetes1.36.1. Testcontainers used disposable PostgreSQL17, Redis7.4, Kafka and
Keycloak26.8.2. Existing live dependencies/data were not test fixtures.

| Command | Actual result | Evidence |
|---|---|---|
| `mvn -B -ntp verify` before changes |442 tests,0 failures/errors/skips; BUILD SUCCESS,4m22s | /private/tmp/payflow2-baseline.log |
| `mvn -B -ntp -Ppayment-lifecycle verify` |491 tests,0 failures/errors/skips; BUILD SUCCESS,8m23s | /private/tmp/payflow2-verified-reactor.log |
| Final wallet verification after additive indexes/risk-event contract finalization |31 tests,0 failures/errors/skips; BUILD SUCCESS,43.108s | /private/tmp/payflow2-final-schema-verify.log |
| `python3 -m unittest discover -s tests/operations -v` |5 passed; no processes/network started | Private file, environment isolation, token replacement tests |
| Wallet and Gateway Docker review builds |PASS; separate :review tags only | /private/tmp/payflow2-wallet-image-complete.log; /private/tmp/payflow2-gateway-image.log |
| Initial checkpoint: both new `docker compose ... config -q` |PASS with dummy in-memory validation values | No up/down, no dependencies started |
| Initial checkpoint: new wallet `kubectl create --dry-run=client -f ... -o name` |PASS: Namespace, Deployment, Service | No apply; replicas0 |
| POM XML / realm, OpenAPI, dashboard JSON / Python syntax |PASS | Parsed actual files |
| `git diff --check` |PASS | Full working diff, including preserved prior work |

Counts are fresh per-module summary lines, not a sum of stale XML reports. The final
wallet run selected WalletIntegrationTest(25), ProviderSecurityTest(5) and
WalletOutboxKafkaTest(1). The unchanged real Keycloak test passed in the full reactor;
final wallet total is32 including it. Do not add repeated runs together as new tests.
The extra index/query-plan test was added after the full491-test run, then verified
in the final31-test wallet selection. No unexecuted492-test full run is claimed.

Financial evidence:20 concurrent3000-minor reservations against10000-minor funding
allow exactly3, leave1000 available and9000 reserved. Eight competing duplicate
transfers produce one effect. Opposite-direction transfers complete without an
unbounded deadlock. Duplicate callback/webhook funding credits once; provider amount
mismatch does not credit. Reversal/release are idempotent. A forced interrupted SQL
transaction rolls back balances/journal. PostgreSQL forbids unbalanced journals,
updates/deletes and later appended legs on a committed journal. Reconciliation is
empty after supported completed flows. Pending funding blocks wallet closure; a
profile email change does not alter the expected provider email snapshot.

API/security evidence: signed JWT + real JWKS HTTP fixture, own-resource404 policy,
wrong audience401, role403, exact source ownership, validation400, safe receipt fields,
request replay, searchable history, protected metrics scope. Real disposable Keycloak
PKCE login, default CUSTOMER, wallet audience, strict existing JWT decoding,
machine metrics scope and disabled password grant passed. No existing realm/user was
modified. Real Redis tests cover two independent limiter instances, concurrent token
consumption, TTL, forged proxy headers and outage503; Guardian outage records REVIEW.
New real Kafka fixture checks aggregate order and publication state. Existing13-test
lifecycle profile includes9 lifecycle and4 machine-client tests; existing poison/DLT,
consumer deduplication and delivery tests passed. Expected error logs in deliberate
failure tests are not hidden or mistaken for a successful fault-free run.

Problems actually found/fixed: audit REQUIRES_NEW pool starvation; deferred trigger
NEW field handling; unknown optional SQL parameter type in history; executable JAR
replacing library artifacts and breaking lifecycle compilation; Keycloak custom scope,
role-composite, email-login and missing subject mapper; incorrect guessed provider
integration response field. Unsupported real payouts now fail before reserving funds.

## Measured bounded k6 smoke

Executed by WalletIntegrationTest against a disposable real wallet HTTP server and
private fixture JWT file,2VUs,5seconds, two authenticated GETs/iteration plus200ms
sleep. Zero financial transactions were created. Limiter is disabled in this read
latency fixture; separate Redis tests verify limiting. Host contains existing workloads
and tests, so these numbers are a smoke measurement, not a capacity/SLO/HPA benchmark.

| Metric | Observed |
|---|---:|
| HTTP requests |96 |
| Request rate |18.84/second |
| p50 HTTP duration |5.26ms |
| p95 |8.62ms |
| p99 |10.43ms |
| HTTP failure rate |0% |
| Failed checks |0 |

Raw ignored outputs: services/wallet-service/target/k6-read-summary.json and
k6-read-output.txt. CPU utilization / scale-up / scale-down were not measured. Other
bounded health/risk-read/rate-limit/explicit isolated-transfer scenarios are provided
but no performance results are invented for them. k6 is optional on CI runners where
not installed; the local test ran (no local skips). Do not load real Paystack.

Actual PostgreSQL EXPLAIN ANALYZE/BUFFERS output is in target/query-plans.txt.
The final fixture used transaction_history Index Scan and postings_journal Bitmap Index Scan. These one-transaction
plans only verify availability/access paths; larger-data plans and saturation remain
unmeasured. Final migration test checks the pending-outbox, risk-retry, funding-due
and history indexes exist.

## Kubernetes integration checkpoint

The full `mvn -B -ntp -Ppayment-lifecycle verify` run passed 501 tests with zero
failures, errors or skips before the subsequently added late-reversal recovery and
Redis recovery changes. The late-reversal PostgreSQL test also passed independently.
Later targeted test results are recorded in the final report; do not sum overlapping
runs into a claimed full-suite total.

A simulated wallet funding survived a Pod deletion and restart, was credited once,
and a failed simulated withdrawal released its reservation once. Read-only SQL then
showed three balanced journals, total debits and credits of 1200 kobo, one funding
journal and six published outbox events. This used the new isolated wallet database.

Controlled k6 health traffic produced 46,000 requests at 353.85 requests/s, p95
203.95 ms, p99 463.62 ms and zero HTTP failures. HPA observations showed 1 → 2 → 3
→ 2 replicas. The first authenticated limit test had 102 allowed, 91 HTTP 429 and
7 HTTP 503 responses; Redis timeout logs coincided with the 503s. After increasing
Redis CPU and command timeout, a repeat produced 107 HTTP 200, 93 HTTP 429, zero
failed requests and p95 1774.73 ms. Three Gateway Pods served 77, 60 and 63 requests.
These are local test observations, not capacity guarantees. JSON evidence is in
`docs/testing/evidence/`.

During subsequent resource contention Gateway probes failed and temporarily left no
ready replicas; the test was stopped and service recovered. Probe budgets were
adjusted. Grafana also required a larger bounded writable temporary directory, memory
limit and disabled automatic plugin installation. The wallet database Pod previously
exited 137; its cause was not established and its PVC and subsequent ledger checks
remained intact. See the runbook and final report for operational limitations.

The subsequent targeted Maven run selected Redis rate limiting, Gateway security,
wallet database integration and provider-security tests: 93 passed, zero failures,
errors or skips. The new disposable-Redis test verified state loss returns 503 until
the risk window expires; the wallet test verified Guardian returns REVIEW during
that quarantine and ALLOW after recovery. This is additional overlapping evidence,
not a new full-reactor result.

At the observability checkpoint Prometheus reported three Gateway targets, wallet,
and Kafka exporter up; nine Kafka consumer lag series and one broker were observed.
The exporter was briefly down during an earlier scrape before recovering. Wallet
Hikari financial and audit pool metrics were present. Grafana health and its six-panel
dashboard were available; Jaeger recorded one trace containing both Gateway and
wallet spans following an authenticated GET. Structured application log samples and
sanitized query results are in `docs/testing/evidence/observability.json`.

During a later full regression run, metrics-server temporarily became unavailable
while application Deployments remained ready. Its Pod had accumulated 17 restarts;
Kubernetes events attributed the latest restart to repeated one-second liveness
probe timeouts. It recovered and `kubectl top node` worked again. The separate
`metrics-server-patch.yaml` proposes a five-second probe timeout; its actual rollout
and sustained behavior must be verified before assuming the issue is resolved.

The final full regression after all recovery changes ran
`JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -Xmx384m" mvn -B -ntp
-Ppayment-lifecycle verify`: **504 tests, zero failures, errors or skips**,
BUILD SUCCESS in 12 minutes 22 seconds. The wallet module included its real
PostgreSQL concurrency, Redis, Keycloak and Kafka fixtures. The earlier 501- and
93-test runs overlap with this result. Full log: `/private/tmp/payflow-latest-full-reactor.log`
(local, not committed).

After the recovery safeguard rollout, an unauthenticated Gateway GET returned 401
and an authenticated wallet GET returned 200. A second bounded read-only k6 test
sent 200 requests across three updated Gateway Pods: 108 HTTP 200, 92 HTTP 429,
zero HTTP failures, p95 1362.05 ms and p99 2869.36 ms. Per-Pod requests were
79, 65 and 56. See `docs/testing/evidence/k6-rate-gate.json`. Fresh Prometheus
scrapes, Grafana and a Gateway-to-wallet trace were observed afterward.

The metrics-server probe patch was applied and its rollout completed; `kubectl top`
and HPA metrics worked immediately afterward. Longer-duration stability remains
unproven, and the earlier restart history is retained above.

The updated legacy Processor and Payment images were rolled out individually using
their existing one-replica `Recreate` strategies. No matching host Java publisher
was running. Before and after, each outbox had zero pending rows. Processor started
with a database connection and joined all three `payment-events` partitions; Payment
started with a database connection and joined all three `payment-processed`
partitions. Exported lag for processor, payment and ledger groups was zero. The
existing audited payment `8810ac87-1143-4c9d-a100-8b42f319c577` remained
SUCCESSFUL for NGN 10; an unauthenticated legacy Gateway GET returned 401. No new
payment was created. Original PostgreSQL, Kafka and Keycloak container IDs and
start times remained unchanged.
