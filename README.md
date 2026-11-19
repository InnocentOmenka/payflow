# PayFlow

Java 21 / Spring Boot microservices for merchant payments and a new NGN wallet
platform. Existing payment processing and accounting are extended, not replaced.

See [backend documentation](docs/README.md), [local runbook](docs/operations/runbook.md),
[API contract](docs/api/api-reference.md), and [verification report](docs/testing/test-report.md).

```sh
mvn -B -ntp -Ppayment-lifecycle verify
```

The wallet uses PostgreSQL double-entry accounting, deterministic Guardian rules,
Redis-backed controls and explicit fake/Paystack-test adapters. Local simulations
are marked; real Paystack funding/payout capability is not implied by passing fake
provider tests. New infrastructure is opt-in and must preserve existing data.
