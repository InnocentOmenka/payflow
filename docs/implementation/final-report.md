# PayFlow 2.0 implementation and local integration report

The existing Java/Spring services and merchant payment lifecycle are retained. A new
wallet service owns customer profiles, NGN wallet accounts, Guardian decisions,
funding, transfers and payout reservations in a separate PostgreSQL database.
Balanced, immutable postings and account updates share one database transaction;
Redis is never the ledger. The existing Keycloak and Kafka are reused, with a
separate `payflow2` realm and wallet event topic. Local Kubernetes now runs the
wallet and its own database and Redis, while the Gateway routes platform requests.

## Provider integration and financial safety

The Paystack adapter accepts test-mode configuration only. Funding initialization
returns the hosted checkout URL; wallet credit requires an independently verified
provider result matching the reference, amount, currency, customer and test domain.
Signed webhooks trigger verification, with duplicate and delayed events handled
idempotently and reconciliation for uncertain results. Browser redirects alone do
not credit funds. The fake provider persists simulated results in the wallet DB.

The opt-in Transfers adapter supports account resolution, recipient creation,
transfer initiation, reference tracking and provider verification. A pending or
uncertain request keeps its reservation. Authenticated verified success settles;
verified failure releases once; a later verified reversal posts a compensating balanced
journal. Conflicting terminal results are quarantined for review. Recipient creation
with an uncertain result requires investigation rather than an automatic repeat.
The ADMIN-only wallet reopen operation is audited and supports recovery after a late
reversal into a closed wallet.

**External blocker:** no Paystack test credentials, test integration ID, publicly
reachable webhook configuration, transfer eligibility or OTP policy were supplied.
Mock provider and local simulator results therefore do not establish real checkout,
webhook delivery, bank resolution or payout capability. Real transfers remain
explicitly disabled by default. Do not use live credentials or infer settlement from
an accepted request.

## Local evidence

The complete reactor with payment lifecycle profile passed 504 tests with zero
failures, errors or skips after the recovery changes; elapsed time was 12 minutes
22 seconds. The earlier targeted and full runs overlap and must not be added as
separate unique tests.
The local simulated funding persisted across a wallet Pod restart and credited once;
a simulated failed withdrawal released once. Subsequent read-only inspection found
three balanced journals (1200 kobo on each side), one funding journal and six
published outbox events.

Prometheus and the Grafana dashboard were available in the local cluster. The
controlled health load generated 46,000 requests at 353.85 requests/s with p95
203.95 ms, p99 463.62 ms and no HTTP failures; Gateway HPA observations were
1 → 2 → 3 → 2. A first rate-limit run had seven 503 responses during Redis timeout
logs; after resource and timeout changes, the repeat had 107 HTTP 200, 93 HTTP 429
and no failed requests, distributed across three Gateway Pods. The repeat p95 was
1774.73 ms. These laptop measurements are not production capacity claims.

An overloaded node caused Gateway probe failures and temporary loss of ready Pods;
the test was stopped, replicas recovered and probe budgets were adjusted. Grafana
needed resource and plugin-download configuration. A wallet database Pod previously
exited 137 for an unconfirmed reason; its persistent volume and subsequent ledger
checks remained intact. See [test evidence](../testing/test-report.md).

## Security, operation and limitations

JWT signatures, issuer, audience, roles and resource ownership are checked; service
credentials are injected through private files and Kubernetes Secrets. Logs and
metric labels are designed to avoid secrets and personal identifiers. Distributed
Redis limits fail closed during connection failures; Guardian records REVIEW on risk
counter failure. The deployed Redis state-loss quarantine has a conservative one-hour availability
cost; its recovery behavior was tested using disposable Redis and the active
Gateway passed a post-rollout shared-limit test.
Local Redis has neither production-grade HA nor authenticated encrypted transport.

The tested Payment and Transaction Processor publisher updates were rolled out one
at a time with single-replica Recreate strategies. Each rejoined its expected
Kafka partitions, its outbox remained empty, and legacy consumer lag was zero.
The previously audited payment remained SUCCESSFUL; no new legacy payment was made.

Existing Kafka/PostgreSQL/Keycloak containers were not recreated. Existing financial
data and Kafka offsets were preserved. No real-money transaction was made. Production
ingress/TLS, independent security review, provider account verification, high
availability and sustained failure/load testing remain outstanding. The observability
stack is local and bounded, not a production monitoring service.

See [API reference](../api/api-reference.md), [runbook](../operations/runbook.md),
[Kubernetes](../infrastructure/kubernetes.md), [Paystack](../fintech/paystack-integration.md)
and the [change inventory](change-inventory.md). The repository and user-owned
pre-existing working changes must be reviewed separately from implementation changes.
