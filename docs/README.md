# PayFlow documentation

PayFlow is a NGN wallet (Java 21, Spring Boot 4.1.2) behind an API gateway, with a
Python AI assistant and a React app. Login uses the Keycloak realm `payflow`.

Start here: [system overview](architecture/system-overview.md),
[service ownership](architecture/service-boundaries.md),
[money and event flow](architecture/data-flow.md), [API](api/api-reference.md),
[runbook](operations/runbook.md).

Financial design: [wallet/ledger](fintech/wallet-ledger-design.md),
[funding](fintech/paystack-integration.md), [reconciliation](fintech/reconciliation.md),
[Guardian](guardian/risk-engine.md). Operations: [Kafka](distributed-systems/kafka.md),
[Redis](distributed-systems/redis.md), [failure recovery](distributed-systems/failure-scenarios.md),
[rate limiting](infrastructure/rate-limiting.md), [Kubernetes](infrastructure/kubernetes.md).

History: PayFlow began as a merchant payment pipeline (payment, processor, ledger,
notification and merchant services). The wallet replaced it and the old services
were removed in December 2026; they remain in Git history. The
[learning notes](learning-notes/README.md), [test report](testing/test-report.md) and
[implementation reports](implementation/final-report.md) are kept as a record of
that journey, so they still mention the old services and the `payflow2` name.
