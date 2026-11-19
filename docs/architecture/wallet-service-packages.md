# Wallet service package architecture

The wallet service is a single Spring Boot application. `WalletApplication` remains
at the root so component scanning discovers the feature packages. The PostgreSQL
wallet database remains one financial transaction boundary; these packages do not
represent separately deployed services or separate databases.

Before this refactor all 20 production classes were directly under
`com.innocodes.payflow.wallet`. Afterward:

```text
com.innocodes.payflow.wallet
├── WalletApplication
├── configuration/        PersistenceConfiguration, WalletTelemetry
├── customer/api/         CustomerController and request record
├── customer/application/ CustomerService
├── funding/api/          FundingController and request record
├── funding/application/  FundingWorkflow
├── guardian/application/ Guardian
├── ledger/application/   WalletAccounting
├── outbox/               WalletOutboxPublisher
├── payout/api/          PayoutController and request records
├── payout/application/   PayoutWorkflow
├── paystack/             PaystackProvider
│   └── infrastructure/   HttpPaystack, FakePaystack, WebhookVerifier
├── security/             WalletSecurity
├── shared/api/           ApiErrors
├── shared/domain/        DomainFailure, Money
├── transfer/api/         TransferController and request record
├── transfer/application/ WalletOperations
└── wallet/api/           WalletController, TransactionResponse
```

`CustomerService` provisions profiles and wallets, checks ownership and records
administrative audit events. `WalletOperations` orchestrates internal transfers,
funding/withdrawal intents, idempotency and review. `WalletAccounting` locks account
rows in deterministic order and posts balanced entries inside the caller's database
transaction. `FundingWorkflow` and `PayoutWorkflow` coordinate provider verification
and reconciliation; `PaystackProvider` is their existing provider boundary, with
real test-mode and persistent simulated adapters. `Guardian` evaluates rules and
uses Redis velocity state plus PostgreSQL audit records. The outbox publisher sends
committed events; JWT and error handling remain shared within this service.

No SQL, database schema, migration, endpoint, event schema, authorization policy,
transaction annotation or provider finality rule is intentionally changed by moving
the classes. The package relocation requires some formerly package-private methods
to be visible to collaborating features; these are internal application methods,
not additional HTTP endpoints. In particular, accounting posting methods require a
caller-managed transaction, just as before.

## Architecture review and follow-up

* `WalletController` still combines transaction history, risk, support, metrics and
  simulator endpoints and performs several direct SQL reads. Further controller
  and read-service separation should preserve authorization and validation. Customer,
  transfer, funding/webhook and payout endpoints now have feature controllers.
* `WalletOperations` has several responsibilities across transfer, funding,
  withdrawal, reviews, idempotency and event creation. Its use of maps for persisted
  rows weakens compile-time contracts. Separating operations needs careful handling
  of transaction proxies, lock order and idempotency, not a mechanical rewrite.
* SQL is embedded in the application services through `JdbcTemplate` rather than
  a repository layer. This keeps existing transaction behavior explicit, but queries
  and row mappings are coupled to orchestration. Extract persistence incrementally
  without changing transaction managers, lock scope or database ownership.
* Some ledger operations and internal workflow methods now cross package boundaries.
  Narrower, explicitly transactional interfaces could improve encapsulation later;
  introducing one in this relocation would add abstraction without changing behavior.
* The application uses Spring Security/Keycloak JWT, JDBC/Liquibase/PostgreSQL,
  Kafka outbox, Redis rate/velocity safeguards and a Paystack provider abstraction.
  Those integrations still need their documented operational controls and the real
  Paystack test-account verification remains an external prerequisite.

The integration tests intentionally exercise real PostgreSQL, Redis, Kafka and
Keycloak fixtures. Their package placement retains package-private provider fixture
access without making provider constructors or fake-provider test helpers public.

## Relocation and verification

| Responsibility | Classes or components |
| --- | --- |
| Customer and wallet access | `CustomerController`, `CustomerService`; wallet reads and closure moved with the customer-owned operations |
| Internal transfers and merchant payments | `TransferController`, `WalletOperations` |
| Accounting | `WalletAccounting` |
| Funding and webhooks | `FundingController`, `FundingWorkflow` |
| Payout | `PayoutController`, `PayoutWorkflow` |
| Risk | `Guardian` |
| Provider integration | `PaystackProvider`, `HttpPaystack`, `FakePaystack`, `WebhookVerifier` |
| Delivery, security and shared infrastructure | `WalletOutboxPublisher`, `WalletSecurity`, `PersistenceConfiguration`, `WalletTelemetry`, `ApiErrors`, `DomainFailure`, `Money` |
| Remaining API and transaction projection | `WalletController`, `TransactionResponse` |

The four feature controllers were extracted from `WalletController`, retaining the
same request DTO fields and validation annotations. A source comparison checked all
32 HTTP mappings and their method bodies against the pre-refactor controller; all
matched after accounting for the method visibility required by an existing test.
The relocated service classes retained their prior method bodies and annotations.

Verification on 2026-11-19: `JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -Xmx384m"
mvn -B -ntp -Ppayment-lifecycle clean verify` completed in 6 minutes 20 seconds with
504 tests, zero failures, errors or skips, matching the prior 504-test baseline. The
wallet module contributed 42 tests, including 34 PostgreSQL-backed integration tests,
six provider-security tests, one Keycloak test and one Kafka outbox test. These are
part of the 504, not an additional count. The tests used disposable infrastructure;
no local Kubernetes deployment or production data was changed by this refactor.
