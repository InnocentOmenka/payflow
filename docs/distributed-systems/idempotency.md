# Idempotency

Mutation endpoints for transfers, merchant payments, funding, withdrawals and
reversals require Idempotency-Key (8–128 bounded characters). The database scopes
keys by authenticated customer, stores a canonical payload SHA-256 and enforces
uniqueness. A transaction-scoped advisory lock serializes the same customer/key.
Same key/same request returns the stored result; changed request conflicts, including
a changed withdrawal recipient. Business references are separately unique.

External funding uses a server-generated PF-UUID reference. Verified terminal state,
unique journal phase and receipt identities prevent duplicate credits. Callback/
manual verification order does not change the financial outcome. Reversal is unique
per original transaction and never edits original history. Notifications have a
unique customer/transaction/status key. Outbox delivery itself can duplicate after
a crash; persisted financial effects remain deduplicated independently of Kafka.

Do not use Redis locks as the sole correctness mechanism or evict financial
idempotency history on a short TTL. Request keys/hashes are internal, omitted from
public transaction receipts. A new key must not be used to blindly retry an uncertain
external initialization: first verify the existing server reference.
