# System overview

The existing merchant payment lifecycle remains Gateway → Payment → Kafka →
Processor → Kafka → Payment / Ledger / Notification. Merchant owns membership,
authorization and webhook configuration. The Processor remains a simulator.

The added wallet-service owns customer profiles, NGN wallets, internal accounting,
funding, transfers, wallet merchant registration, withdrawals, Guardian decisions
and customer notification inbox. Combining these financial aggregates is deliberate:
a completed transfer changes both balances and balanced postings in one PostgreSQL
transaction. The existing Ledger's merchant capture books remain independent.
There is no synchronous cross-database balance update.

```mermaid
flowchart LR
  UI[Future PKCE client] --> KC[Keycloak payflow2 realm]
  UI --> G[Existing API Gateway]
  G --> P[Existing Payment lifecycle]
  G --> W[Wallet service]
  W --> DB[(Wallet PostgreSQL)]
  W --> R[(Redis: rate limits and velocity)]
  W --> A[Fake or Paystack test adapter]
  DB --> O[Ordered transactional outbox]
  O --> K[Kafka wallet events v1]
```

Passwords belong only to Keycloak. A validated `(issuer, subject)` maps to one
customer profile; email is profile/contact data, not an authorization identifier.
The independent development realm avoids mutating the existing merchant realm.
Wallet balances and ledger postings are authoritative in PostgreSQL; Redis loss
must never create funds or bypass a required risk decision.

The wallet service now runs in the independent local `payflow2` namespace, with a
separate PostgreSQL volume and Redis. The Gateway routes platform requests to its
ClusterIP service. The existing merchant payment lifecycle remains separate.
The fake provider persists its simulated state in the wallet database; it is not a
real provider. See the [verification report](../implementation/final-report.md).

See [wallet service packages](wallet-service-packages.md) for responsibilities and the refactoring review.
