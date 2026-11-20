# PayFlow backend documentation

PayFlow 2.0 extends the existing Java 21 / Spring Boot 4.1.2 / Spring Cloud
2025.1.4 reactor. Existing merchant payment APIs remain supported. New customer
consumer wallet APIs live under `/api/v1` and use a separate audience and local realm.

Start with [architecture audit](architecture/architecture-audit.md),
[system overview](architecture/system-overview.md), [API contract](api/api-reference.md),
[runbook](operations/runbook.md), [test evidence](testing/test-report.md), and
[implementation report](implementation/final-report.md).

Financial design: [wallet/ledger](fintech/wallet-ledger-design.md),
[funding](fintech/paystack-integration.md), [reconciliation](fintech/reconciliation.md),
[Guardian](guardian/risk-engine.md). Operations: [Kafka](distributed-systems/kafka.md),
[Redis](distributed-systems/redis.md), [failure recovery](distributed-systems/failure-scenarios.md),
[rate limiting](infrastructure/rate-limiting.md), [Kubernetes](infrastructure/kubernetes.md).

Existing learning notes are historical deployment evidence, not instructions to
recreate dependencies. No existing running realm, database or topic was modified
by this implementation. New infrastructure files are opt-in, not automatically applied.
