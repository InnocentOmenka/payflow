# PayFlow Guardian

Guardian is deterministic Java policy, not an opaque model. PostgreSQL stores
append-only rule versions and durable decisions. Global defaults can be overridden
per customer (including registered merchants). The API field maxPerMinute is
the maximum count per configured windowSeconds (60 by default); it is not an
additional independent minute bucket when that window is changed. Admin APIs append versions under
an advisory lock; existing decision history retains the applied version.

Signals: amount block/review thresholds, configured-window velocity, three or more
failed transactions in the last hour, repeated reference attempts in ten minutes,
and amount above ten times the prior 30-day average. Reason codes and scores are
returned/stored explicitly. Merchant payments also check the destination merchant's
rules. Duplicate successful idempotent replay returns the stored transaction, without
creating another financial decision/posting.

Redis atomically increments counters and sets bounded TTL in one Lua operation.
Unavailable Redis produces REVIEW, never an automatic ALLOW. Distributed request
rate limiting independently fails closed with 503. Important decisions commit with
an audit outbox in an independent two-connection pool, so financial rollback does
not erase evidence or starve the ten-connection financial pool under concurrency.

ALLOW permits normal validation/posting. BLOCK denies execution. REVIEW stores an
unposted intent; an ADMIN may approve/reject, with audit and current account/funds
validation. Rule changes do not retroactively rewrite decisions. A review approval
is an explicit human override, not a fresh hidden score. Provider verification is
still mandatory after funding approval.

False positives: new users have little amount history, shared-IP limits can affect
households, and retries after network failures can raise velocity. Explain decisions,
monitor rejection rates and use scoped rules/review instead of deleting audit rows.
No machine-learning or Python dependency is on the financial critical path.
