# Service and data ownership

| Component | Owns | Talks to |
|---|---|---|
| API gateway | Routing, token check, rate limits, correlation IDs | Wallet service (`/api/v1/**`), Redis |
| Wallet service | Customers, wallets, ledger, funding, transfers, merchants, withdrawals, Guardian, inbox | Own PostgreSQL, Redis, payment provider adapter, wallet outbox, AI service |
| AI service | Assistant prompts, help-text retrieval, eval set | LLM provider; wallet tools via the Java service only |
| Keycloak | Passwords, roles, sessions, access tokens | Issuer/JWKS and PKCE |

Merchants are wallets: an admin maps a merchant code to a customer's wallet, and
customers pay that code. Platform roles (ADMIN, MERCHANT, SUPPORT) are honoured only
in tokens issued to the portal client, so a service-account token can never act as
an admin.

The AI service never sees the database. It asks the wallet to run a fixed set of
read-only tools, and the wallet runs them as the signed-in customer, so the model
can only read that customer's data and cannot move money.
