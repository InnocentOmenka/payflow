# Backend API and frontend contract

Existing APIs and merchant authorization remain unchanged. New wallet APIs use
`/api/v1` through Gateway (or8087 for isolated service tests). Obtain a
Keycloak payflow2 PKCE access token: audience payflow-wallet-api, authorized client
payflow-wallet-portal, role CUSTOMER/MERCHANT/ADMIN. Passwords stay in Keycloak;
there is no custom password database or insecure password-grant login endpoint.
[OpenAPI artifact](payflow2.openapi.json) defines the new request contracts.

| Method and suffix | Purpose / access |
|---|---|
| POST /customers | Idempotent profile + oneNGN wallet provisioning |
| GET, PUT /customers | Own profile; suspension blocks profile mutation |
| GET /wallets, /wallets/{id} | Own wallets and AVAILABLE/RESERVED/PENDING minor-unit balances |
| POST /wallets/{id}/close | Only own zero-balance wallet without unresolved intents |
| POST /platform/admin/wallets/{id}/reopen | ADMIN-only audited reopening of a closed wallet for an active customer, including recovery after a late payout reversal |
| POST /transfers | Atomic customer-to-customer transfer |
| POST /merchant-payments | Transfer only to registered active merchant wallet |
| POST /platform/merchant/register | MERCHANT/ADMIN registers own wallet-domain merchant |
| POST /fundings | Initialize fake/test external funding, not a credit |
| POST /fundings/{id}/verify | Owner initiates trusted provider verification |
| POST /withdrawals | Reserve money; in enabled test mode submit once and hold on uncertainty |
| POST, GET /withdrawal-recipients | Validate/create and list own test-mode recipients; POST requires Idempotency-Key |
| GET /withdrawals/{id}, POST /withdrawals/{id}/verify | Own provider state or authenticated server verification |
| GET /transactions/{id} | Owner/source or recipient-scoped receipt |
| GET /transactions?page=0&size=20&status=SUCCESSFUL&reference=... | Own/incoming history, bounded pagination and exact optional filters |
| GET /notifications?page=0 | Own durable status inbox,50 per page |
| POST /platform/provider/webhook | Public transport endpoint; fresh provider signature mandatory |
| GET /platform/support/status/{reference} | SUPPORT/ADMIN; minimal status, audit read |
| POST /platform/admin/customers/{id}/{ACTIVE or SUSPENDED} | ADMIN audited suspension/reactivation |
| GET /platform/admin/reconciliation, /platform/admin/risk-decisions | ADMIN financial/risk inspection |
| POST /platform/admin/risk-rules | ADMIN append global versioned policy |
| POST /platform/admin/customers/{id}/risk-rules | ADMIN append scoped customer/merchant policy |
| POST /platform/admin/transactions/{id}/review | ADMIN explicit approval/rejection |
| POST /platform/admin/transactions/{id}/reverse?reference=... | ADMIN internal reversal, never provider refund |
| POST /platform/admin/simulator/funding/{id}/{success or failed} | ADMIN; fake adapter only |
| POST /platform/admin/simulator/withdrawals/{id}/{success or failed} | ADMIN; fake adapter only |
| GET /platform/metrics | Only payflow-observability machine client with metrics.read scope |

Create/update APIs currently return200 (void endpoints have empty body). Validation400,
missing/invalid token401, denied role403, concealed missing/unowned resource404, domain/constraint conflict409,
rate rejection429 +Retry-After, dependency/control failure503. Errors use `code`;
a domain error may include a sanitized `message`. Never depend on a raw exception.
`X-Correlation-ID` is validated or generated and returned; no JWT appears in errors.
CORS allows configured exact origins (localhost5173 default), Authorization,
Content-Type, Idempotency-Key and X-Correlation-ID, with credentials disabled.

Transfer/merchant request:
```json
{"sourceWallet":"SOURCE_UUID","destinationWallet":"DESTINATION_UUID","amount":"10.00","currency":"NGN","reference":"fixture-transfer-001"}
```
Funding: `walletId, amount, currency, reference`. Withdrawal adds `recipientCode`; recipient creation takes `accountNumber,bankCode`.
Profile: `displayName,email`. Rules: `maxAmountMinor,reviewAmountMinor,maxPerMinute,
windowSeconds`. Review: `approve` boolean. Mutation financial endpoints require a
stable8–128 character Idempotency-Key. References8–100 alphanumeric/underscore/hyphen.

Receipt fields: id,reference,kind,status,amount_minor,currency,source_wallet,
destination_wallet,simulated,provider_reference,authorization_url,created_at,updated_at.
Money in requests is decimal NGN; response minor amounts are kobo. HTTP receipt IDs
are UUIDs; PostgreSQL timestamp strings include offset, do not assume local timezone.
Internal request hashes, keys and payout recipient tokens are omitted. History returns
an array (size<=100); there is no total-count promise. Wallet detail returns walletId,
currency,buckets; each bucket has bucket and balance_minor. No frontend was modified.

A private header file can keep tokens out of shell arguments/history:
```sh
curl --header @.local-private/customer-headers http://localhost:8087/api/v1/wallets
```
The file contains the Authorization header, mode0600; do not commit or print it.
Run financial example requests only against an explicitly disposable fake dataset.
Fake authorization_url is a marker, not an implemented browser checkout; use the
protected simulator API for deterministic local settlement. Real Paystack redirects
are only checkout navigation and do not prove payment.

## Deployed local integration

The Kubernetes verification realm issuer is `http://localhost:8180/realms/payflow2`;
Gateway can be forwarded with `kubectl -n payflow port-forward service/api-gateway
18080:8080`. The optional independent Compose setup uses port8280 instead; do not
mix their issuer settings. An administrator must enable the Paystack test Transfers
capability only after verifying account eligibility and OTP policy. Missing or
unverified configuration returns503 before funds are reserved. Transfer `PENDING`
includes a provider timeout or OTP requirement; never display it as successful.
`SUCCESSFUL` and `FAILED` follow trusted provider verification; `REVERSED` means a
later verified provider reversal has been balanced by a compensating journal.
A contradictory terminal provider result is quarantined for manual review.
