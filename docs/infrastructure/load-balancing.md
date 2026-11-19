# Load balancing and replica safety

Existing Kubernetes Services distribute new connections across Ready endpoints.
Gateway validates JWTs locally, stores no session and can run multiple replicas.
Wallet idempotency and balances use PostgreSQL locks/constraints; Redis coordinates
request limits across replicas. Per-process rate counters are not used.
Connection pool maximums (10 financial +2 audit per wallet replica) and provider
bulkhead8 must be budgeted against downstream capacity before scaling.

An existing user-prepared Gateway HPA is already active in the cluster (1–3, CPU60%).
Its dirty manifest and load script were preserved, not rewritten or reapplied.
The HPA changed Gateway replicas during controlled read-only load; no live payment writes were used.
CPU scaling is only meaningful with CPU requests and working metrics-server;
measure request rate, p95/p99, 5xx, CPU, replicas and database/provider saturation.

`kubectl port-forward service/...` normally selects a single backing Pod and is not
proof of Service load distribution. Use an in-cluster load client or reviewed ingress
for a scaling demonstration; remain within laptop limits. Do not autoscale the
legacy Payment/Processor/Merchant publishers based solely on Gateway safety.
Gateway authentication/routing tests and PostgreSQL/Redis concurrency tests validate
components; the repeated in-cluster test exercised the shared limit across three Gateway Pods.

The fake provider now persists simulated pending results in the isolated wallet
database, so a wallet Pod restart preserves a pending fixture. Keep wallet scaling
conservative: account locks and outbox claims protect financial effects, but a
multi-replica wallet rollout has not been load-tested. Gateway remains the only HPA.

A read-only in-cluster k6 health run actually drove the Gateway HPA from one to three
replicas and later to two. It sent 46,000 requests at 353.85 requests/second average,
with 0 HTTP failures, p95 203.95 ms and p99 463.62 ms. This was a local laptop test,
not a throughput guarantee. A separate authenticated rate-limit run saw 102 successful
reads, 91 HTTP429 responses, and seven HTTP503 failures. Wallet Redis-unavailable
metrics counted seven; timeouts were also observed under concurrent load. Controls
failed closed. A longer configured Redis timeout, additional Redis CPU and probe
time budgets were applied. The repeat returned 107 HTTP 200 and 93 HTTP 429 with
zero failures; p95 was 1774.73 ms. See `docs/testing/evidence/kubernetes-hpa.json`.
