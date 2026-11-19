# Paystack test funding

The default adapter is explicitly `fake`; no provider network request occurs.
Initialization returns a simulated checkout URL/result. Only an ADMIN simulator
endpoint can settle it; normal customer verification cannot invent success.
Simulated results persist `simulated=true`. The fake provider stores its explicitly simulated state in the isolated wallet
database. A Kubernetes wallet Pod restart preserves pending fixture transactions.
This state is not evidence of a real Paystack payment.

`PAYFLOW_PROVIDER_MODE=paystack-test` selects the HTTP adapter, which rejects live
keys and requires an expected integration identifier. No live mode exists. The
base URL is fixed HTTPS `api.paystack.co`; redirects are not followed. Initialization
POST is attempted once, with a 4-second request deadline / 2-second connect deadline.
Uncertain outcomes remain UNKNOWN and are verified/reconciled by reference instead
of blindly repeating a charge request. GET verification has at most three attempts,
bounded exponential backoff/jitter, semaphore bulkhead and a simple circuit breaker.

Contracts checked against official documentation on 2026-11-19:
[transactions](https://paystack.com/docs/api/transaction/),
[webhooks](https://paystack.com/docs/payments/webhooks/),
[transfers](https://paystack.com/docs/transfers/).
Initialize `/transaction/initialize` with email, server-generated reference,
NGN amount in minor units and stringified metadata. Verify
`/transaction/verify/{reference}` using the same configured secret key. The key
binds requests to the provider integration; a guessed `data.integration` response
field is not used. Returned metadata must match the server-stamped configured
integration and funding reference, in addition to reference, test domain, integer
amount, currency and the customer email snapshotted when the intent was created. Metadata is correlation, not a
replacement for authenticated server-side verification.

Modern `Paystack-Signature` uses a fresh timestamp and HMAC-SHA512 over
`timestamp.rawBody`, verified against the configured webhook signing secret using
constant-time comparison. Timestamp tolerance is five minutes. Legacy
`x-paystack-signature` over raw bytes is disabled unless explicitly enabled.
A supplied invalid modern signature cannot downgrade to legacy. Raw receipt hashes
and provider event IDs detect replay/conflicting payloads. Duplicate delivery cannot
credit twice because the funding row is locked and terminal posting is unique.
Webhook handling always verifies with the provider; browser redirects never credit.

A bounded scheduled reconciliation scan revisits pending/unknown references with
persisted exponential retry scheduling. Unexpected amount/currency/customer or
metadata fails closed. No card, CVV, provider authorization object or token is stored.

## Test transfers and payout safety

The transfer adapter is opt-in with `PAYSTACK_TRANSFERS_ENABLED=true`, requires a
`sk_test_` key and an eligible test account. It resolves `/bank/resolve`, creates a
NUBAN `/transferrecipient`, sends one `/transfer` POST with a server-generated
reference, and verifies `/transfer/verify/{reference}`. Validate actual domain,
integration, reference, amount, NGN, recipient and provider transfer code before
any financial finalization. No account number is stored in the local recipient row;
the account's last four digits and a customer-scoped fingerprint are retained.
A new idempotency key cannot be silently rebound to an existing recipient.

Reservation and payout intent commit atomically before the provider call. Once
submission is claimed, a timeout or interruption remains UNKNOWN and funds stay
reserved; retries verify the original reference and never resend the POST. A
provider success is settled only after authenticated server verification. A
verified failure releases funds once; a verified reversal after success posts a
new balanced compensating journal. A contradictory terminal status is quarantined
for review. Signed transfer webhooks trigger server verification; the webhook body
alone cannot settle or release funds. Reconciliation checks pending/unknown and
successful attempts. An uncertain recipient creation is not blindly retried; its
recovery currently requires provider dashboard investigation.

Paystack may require an OTP: the adapter retains funds and leaves the transfer
pending until the provider reports finality. It does not disable OTP or supply an
OTP on the user's behalf. Account resolution, transfers, OTP and webhook behavior
must be validated against the actual test account's permissions.

External blockers: a test secret key, integration ID, signing secret, public HTTPS
webhook endpoint configured in the Paystack test dashboard, and confirmed test
transfer eligibility/OTP policy were not supplied. Real Paystack initialization,
hosted checkout, webhook delivery, bank resolution and payouts have not been run.
Mock HTTP and real PostgreSQL tests do not prove provider-account behavior. Never
use a live key or infer a successful bank payout from an accepted request.
