# Financial and event flow

1. Customer completes Keycloak authorization-code + PKCE login. The portal sends
   the bearer token to Gateway; Gateway and wallet independently validate signature,
   exact issuer, expiry, wallet audience, authorized client and role.
2. Profile registration binds the JWT subject and creates exactly one NGN wallet
   with AVAILABLE, RESERVED and PENDING buckets in one database transaction.
3. Transfer validates the authenticated source owner and active account state.
   Guardian uses bounded Redis counters and durable rules/history. A transaction
   scoped idempotency lock serializes the same customer/key; a different payload
   under that key conflicts. Accounts are locked in UUID order.
4. Debit source liability, credit destination liability, update cached balances,
   terminal transaction state, notification inbox and outbox all commit together.
5. Funding first stores the intent. Initialization is not proof of payment. The
   provider reference is server generated. A fresh signed webhook or owner verify
   triggers a server verification call, then row-locked, idempotent balanced credit.
6. Withdrawals move available liability into reserved liability. Simulated final
   failure releases it; simulated final success clears it. The opt-in test transfer
   adapter keeps uncertain/pending funds reserved. Only authenticated provider
   verification settles, releases, or compensates a verified reversal; provider
   acceptance alone cannot complete a payout.
7. Optional outbox publication sends `payflow.wallet.events.v1`, keyed by aggregate,
   only after a durable intent exists. Broker acknowledgement precedes published
   marking. Crash between acknowledgement and marking can duplicate delivery.

Risk denials are recorded in a separate small audit connection pool and transaction,
so rolling back a denied operation does not erase the decision. That audit write
also creates its risk outbox record atomically. Redis is never the books of account.
