# ADR001: co-locate wallet state and its authoritative ledger

Accepted for this implementation. Existing Ledger keeps legacy merchant capture
postings. New wallet-service owns customer profiles, NGN wallets and their own
immutable journal/postings in a new database. A customer/wallet and all balance
buckets/postings are never split across database transactions/services.

Funding credits debit provider clearing (asset), credit wallet available (liability).
Internal transfers debit sender liability and credit receiver liability. Withdrawals
first move available liability to reserved liability; verified completion debits
reserve and credits clearing. Failure releases reserve. Reversal creates new opposite
postings; it cannot edit/delete history and can fail if recipient has spent funds.

All mutations lock account UUIDs in deterministic sorted order, reject negative
customer buckets and execute in one PostgreSQL transaction with business/idempotency
constraints. Deferred database triggers reject unbalanced or empty journals. Ledger
reconciliation compares cached account balances with sum of immutable normal-side
postings. Redis is never the financial authority. No cross-service ACID or global
Kafka exactly-once claim. This avoids an unsafe wallet/remote-Ledger dual write.

Merchant wallets identify wallet-domain merchants assigned by trusted identity roles;
legacy merchant membership/catalog authorization stays independent. Mapping legacy
merchant IDs into wallet settlement requires an explicitly authorized onboarding
mapping; a caller cannot claim another legacy merchant identifier.
