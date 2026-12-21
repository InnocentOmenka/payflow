# PayFlow frontend

React, TypeScript and Vite frontend for PayFlow. Authentication uses the existing Keycloak authorization-code flow with PKCE; access tokens remain in the Keycloak client and are sent only to the Java API gateway. Customer, wallet, and transaction data shown in the UI comes from authenticated backend responses. After Keycloak registration, onboarding asks the backend to create the customer and NGN wallet; it is shown only for the `CUSTOMER_NOT_REGISTERED` API error.

## Local development

1. Run `npm ci` in this directory.
2. Copy `.env.example` to `.env.local` and set `VITE_KEYCLOAK_URL`, `VITE_KEYCLOAK_REALM`, and `VITE_KEYCLOAK_CLIENT_ID` for your test realm/client. These are public browser configuration, not secrets. Configure the Keycloak client redirect URI for the frontend origin.
3. Start the API gateway on `http://localhost:18080`, its dependent services and Keycloak. Vite proxies `/api` to `VITE_DEV_API_PROXY_TARGET`, which defaults to that local gateway.
4. Run `npm run dev` and open the URL printed by Vite.

Run `npm test`, `npm run lint`, and `npm run build` for focused tests, ESLint, TypeScript validation, and a production build. Production builds require the three public Keycloak settings and reject non-HTTPS production identity/API URLs; use the actual HTTPS deployment values. For static hosting, see [deployment preparation](docs/deployment.md). The API base defaults to same-origin `/api`; use `VITE_API_BASE_URL` for an HTTPS gateway on another origin.

## Architecture and routes

- `/` — authenticated customer dashboard, account setup, handle, funding, and transfers.
- `/transactions` — authenticated server-paginated history, exact-reference/status filters, backend transaction details, and printable receipts.
- `/pay-merchant` — authenticated merchant-code lookup and merchant payment.
- `/assistant` — authenticated chat with the PayFlow assistant (help-centre answers with sources, and look-ups of your own balance and transactions).
- `src/auth/` — Keycloak initialization, login, registration, logout, and session-expiry handling.
- `src/api/customer.ts` — bearer-authenticated API gateway client with response-shape validation and customer/wallet/transaction contracts.
- `src/funding/`, `src/transfers/`, and `src/transactions/` — financial journeys, recoverable payment attempts, and transaction views.
- `src/assistant/` — assistant chat page and pure history/citation helpers. The browser talks only to the Java gateway, never to the AI service or an LLM provider.
- `src/shared/` — handle, transaction status, and idempotent attempt helpers. Tailwind CSS is used without an additional component library.

Unknown routes render the dashboard after authentication. `AuthProvider` gates all app routes; signed-out users see only the sign-in/registration screen. Passwords and reset links are managed by Keycloak, not this application. To recover a password, open secure sign-in and select Keycloak's “Forgot password?” option; this requires password reset to be enabled in the configured realm.

## Current scope and limitations

The dashboard uses `GET /api/v1/customers`, `GET /api/v1/wallets`, `GET /api/v1/wallets/{id}`, and `GET /api/v1/transactions`. Account setup uses `POST /api/v1/customers`. Handle registration uses `PUT /api/v1/customers/handle`; the immutable registered handle can be copied or shared. Recipient lookup uses `POST /api/v1/customers/recipients/resolve`. The transfer form requires a current verified name/handle before review and preserves the same idempotency key and request for uncertain-result recovery. Responses are validated before display; wallet balances come directly from the backend. The dashboard shows five recent transactions.

For Paystack checkout, the frontend return URL is the dashboard root `/` on the **same origin** used to start funding (for example, `http://localhost:5173/` for local development). The backend agent is configuring `callback_url` during initialization; provider acceptance and deployment configuration remain to be verified. After a full-page return in the same browser tab, the dashboard retrieves the funding ID from session storage and asks the backend to verify it. The redirect itself does not confirm success. Session storage is scoped to the origin and tab: a different hostname, scheme, port, browser or tab cannot recover the attempt. The saved request also preserves the idempotency key for retry after an uncertain initialization; do not clear tab storage while an attempt is unresolved. Authentication redirects return to `/` on the current origin and retain the attempt for the same signed-in subject. If recovery is unavailable, consult transaction history and support before starting another payment.

Transfers use `POST /api/v1/transfers` and `GET /api/v1/transactions/{id}` for recovery. The resolved destination wallet identifier is kept out of the rendered UI. An unresolved attempt is retained in session storage in the same browser tab so the same request and idempotency key can be retried. Keep this storage until the result is resolved and check the transaction reference before making a new attempt. The frontend journey is not yet verified against deployed services or a live test transaction.

Transaction history is available at `/transactions` and uses `GET /api/v1/transactions` with server-side pagination, status and exact reference filters, plus `GET /api/v1/transactions/{id}` for details. The endpoint does not support date or type filters or return a total count, so a full final page may have a next page with no results. Production hosting must serve the app's `index.html` for client-side routes.

Merchant payments are available at `/pay-merchant`. Administrators map a merchant code to an eligible wallet (`POST /api/v1/platform/admin/merchants`); customers enter the code, the UI calls `POST /api/v1/merchant-payments/resolve` and shows the verified merchant name before review, and payment uses `POST /api/v1/merchant-payments` with the resolved destination and one stable idempotency key. Unknown, suspended or ineligible codes share one 404. The backend rechecks eligibility at submission, so a merchant suspended after lookup cannot be paid. Wallet UUIDs are never entered or shown.

The assistant page sends each question to `POST /api/v1/customers/assistant` with up to 6 earlier turns (completed question/answer pairs) for follow-ups. The Java wallet service runs the agent loop and read-only tools as the signed-in customer; the browser never calls the Python service or an LLM provider. Answers are rendered as plain text, `[kb:…]` markers become source chips, and nothing is stored: refreshing the page clears the chat. A 503 shows "unavailable" and a 429 asks the user to wait. See `ai-service/docs/assistant.md` for the design and evals.

See [the manual MVP checklist](docs/manual-mvp-checklist.md) for browser verification. Financial actions require explicit approval and test accounts before execution.

The prepared, undeployed Keycloak theme and identity-team handoff are documented in [keycloak-theme/README.md](keycloak-theme/README.md). The working-tree backend specifies `CUSTOMER_NOT_REGISTERED` for onboarding; deployment of that contract must be verified. Other 404s, 403s, and service errors do not trigger account setup.

## Testing and verification

`npm test` runs Node's built-in tests for domain helpers, idempotent funding/transfer recovery, recipient validation, and assistant history and citation handling. These are unit tests with local fixtures, not browser tests or live backend integration tests. The GitHub Actions frontend workflow runs tests, lint, and a production build using reserved `.invalid` public identity values; it does not deploy Pages or verify live service integration.

Use the [browser acceptance checklist](docs/browser-acceptance.md) with a configured non-production Keycloak/API deployment. No real financial transactions were submitted as part of the local test suite. See [the assistant design](../ai-service/docs/assistant.md) for the AI architecture and evals.md) for current completion state and continuation steps.
