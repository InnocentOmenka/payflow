# Wallet and accounting design

NGN only; HTTP input amounts are decimal major units with at most two fractional
digits. `Money.minor` uses exact BigDecimal conversion to signed 64-bit minor units;
no rounding, float or double. Persisted amounts/balances and response `amount_minor`
are kobo. Positive amounts only; arithmetic/database overflow aborts the transaction.
One wallet per customer/currency is enforced by a unique constraint.

Customer wallet accounts are CREDIT-normal liabilities. Funding: debit external
clearing, credit AVAILABLE. Transfer: debit source AVAILABLE, credit destination
AVAILABLE. Reservation: debit AVAILABLE, credit RESERVED. Successful payout:
debit RESERVED, credit clearing. Failed payout: debit RESERVED, credit AVAILABLE.
Clearing is DEBIT-normal and may be negative; customer buckets may not go negative.

Postings and balance updates occur on the same connection and transaction. Accounts
are locked `FOR UPDATE` in UUID order. Active customer/wallet locks prevent racing
suspension/closure with a new operation. The cached account balance can always be
recomputed from signed postings. Immutable posting/journal triggers forbid UPDATE
and DELETE. New legs are accepted only in the journal-creation database transaction;
a committed journal cannot acquire a later balanced pair. Deferred database constraint triggers reject empty or unbalanced
journals at commit. Each transaction/phase has at most one journal.

Reference uniqueness, customer/idempotency-key uniqueness, canonical payload hash
and transaction-scoped advisory locks prevent duplicated economic effects. A
reversal is a new immutable transaction/journal linked uniquely to its original;
original postings are never edited. Reversal can fail if the recipient has spent
funds. Only completed internal transfer/merchant payments are reversible here.
A provider refund is not implemented by pretending an internal reversal refunds a card.

States include PENDING, REVIEW, SUCCESSFUL, FAILED and UNKNOWN for uncertain external
initialization. REVIEW never posts spendable funds until explicit authorized review.
No completed internal transfer has a cross-service intermediate state. Wallet closure
requires all three balances zero. Schema is in the wallet's new Liquibase history;
no existing service migration was rewritten.

Real PostgreSQL integration tests exercise competing withdrawals, duplicated
transfers, opposite-direction locking, rollback after interruption, database
immutability, reconciliation, duplicate credits and reversals. See the test report
for actual counts and evidence; unit mocks are not concurrency evidence.
