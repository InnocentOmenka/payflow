# ADR002: trusted verification, explicit simulation and uncertainty

Default fake adapter is deterministic, reports simulated=true, and only changes
funding state via explicit authenticated ADMIN simulator operations. It never calls
Paystack. Test-mode HTTP adapter requires sk_test_ credentials and integration ID;
no live-key path. Provider initialization is attempted once after durable UNKNOWN
state; uncertainty is reconciled by reference, never blindly retried as a new credit.
GET verification uses bounded retries/timeouts and a small circuit breaker.

Verified reference/amount/currency/integration/customer and test-domain checks precede
credit. Callback/webhook ordering cannot bypass transaction row locks or unique
posting phase. Modern Paystack-Signature authentication checks raw bytes, timestamp
and constant-time HMAC-SHA512. Legacy x-paystack-signature is explicit opt-in; a modern
header never falls back to legacy if invalid.

Official docs checked 2026-11-19:
https://paystack.com/docs/payments/webhooks/
https://paystack.com/docs/api/transaction/
https://paystack.com/docs/transfers/single-transfers/

External payouts are not implemented as successful merely because initiation was
accepted. Local withdrawal simulator reserves/releases/captures funds with explicit
simulated status. Real recipient/account capability is an external integration gate.
