# Service and data ownership

| Component | Ownership | Integration |
|---|---|---|
| API Gateway | Exact routing, JWT boundary, optional distributed limits | Existing merchant APIs, consumer wallet resources under `/api/v1`, and privileged wallet routes under `/api/v1/platform/**` |
| Merchant | Existing merchant catalog, membership, webhook configuration | Internal resolver and configuration events |
| Payment | Existing merchant payment requests, idempotency, result state | `payment-events`, `payment-processed` |
| Processor | Existing simulated processing results and outbox | Independent consumer group |
| Ledger | Existing merchant capture journals / clearing and payable entries | Idempotent processed-event consumer |
| Notification | Existing durable merchant webhooks, retry and security controls | Existing processed/config event consumers |
| Wallet (new) | Customers, wallets, internal books, funding, transfers, Guardian, inbox | Own PostgreSQL, Redis, provider adapter, wallet outbox |
| Keycloak | Passwords, roles, sessions, access tokens | Issuer/JWKS and PKCE |

The wallet merchant directory is intentionally distinct from the legacy merchant
catalog: a trusted MERCHANT principal registers its own provisioned wallet. No
caller-supplied legacy merchant ID is accepted as proof of ownership. A future
catalog mapping requires an authenticated integration and explicit migration;
this implementation does not invent equivalence between the two identities.

Wallet accounting is not delegated across HTTP to the legacy Ledger. This avoids
a distributed ACID assumption. External funding clearing and internal customer
liabilities balance within the wallet books. Production bank reconciliation and
merchant settlement are separate obligations, not implied by a wallet transfer.
