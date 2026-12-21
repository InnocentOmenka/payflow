# System overview

PayFlow has two Java services, one Python service and a web app.

- **API gateway** checks the access token, applies rate limits (per IP, then per
  user), strips identity headers and forwards `/api/v1/**` to the wallet. It keeps
  no state, so it can run as many copies as needed.
- **Wallet service** owns customer profiles, NGN wallets, the double-entry ledger,
  funding, transfers, merchant payments, withdrawals, Guardian risk decisions and the
  notification inbox. Keeping these together is deliberate: a transfer changes both
  balances and writes balanced ledger lines in one PostgreSQL transaction.
- **AI service** answers customer questions. It retrieves help text and asks the
  wallet to run read-only tools under the customer's own token.
- **React app** logs in with Authorization Code + PKCE.

```mermaid
flowchart LR
  UI[React app] --> KC[Keycloak realm payflow]
  UI --> G[API gateway]
  G --> W[Wallet service]
  W --> DB[(Wallet PostgreSQL)]
  W --> R[(Redis: rate limits and velocity)]
  W --> P[Fake or Paystack test adapter]
  W --> AI[AI service] --> LLM[LLM provider]
  DB --> O[Ordered transactional outbox]
  O --> K[Kafka wallet events v1]
```

Passwords belong only to Keycloak. A validated `(issuer, subject)` maps to one
customer profile; email is contact data, not an authorization identifier. Wallet
balances and ledger postings are authoritative in PostgreSQL; losing Redis must
never create funds or skip a required risk decision. The fake provider stores its
simulated state in the wallet database; it is not a real provider.

See [wallet service packages](wallet-service-packages.md) for the code layout.
