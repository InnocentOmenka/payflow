# PayFlow frontend implementation progress

Updated: 2026-12-10

## Completed in the current frontend sprint

- Kept Keycloak authorization-code/PKCE authentication, registration, logout, protected routes, session-expiry handling, and onboarding behind the backend `CUSTOMER_NOT_REGISTERED` response. Sign-in preserves a requested deep link; account registration returns to onboarding at `/`.
- Added an explicit password-recovery entry point to Keycloak sign-in. Recovery still depends on the configured realm enabling Keycloak's reset flow.
- Improved the responsive customer dashboard with backend-sourced balance cards, profile state, accessible loading/error/empty states, handle copy/share, direct links, and status badges.
- Preserved Paystack funding recovery and transfer recovery with the original request/reference/idempotency key. Shared submission locking prevents concurrent retries from dispatching duplicate requests. A verified recipient handle and registered name remain prerequisites for transfer review.
- Improved paginated transaction history, status/reference filters, transaction detail receipts, and print-only receipt output. Only a backend-confirmed successful financial status triggers dashboard refresh.
- Removed the merchant-payment page from authenticated routes and navigation. The backend has a merchant-payment endpoint but no verified customer merchant-code lookup/destination contract; there is no live merchant payment action.
- Added a responsive authenticated AI assistant page and contract-injected UI types for conversation lists/history, new conversations, streamed messages, citations, cancellation, retry, and supported assistant use cases. The live page has no client/adapter and displays an unavailable state until the authenticated Java façade contract exists. Markdown is rendered as React text/elements; unsafe links are rejected.
- Updated frontend setup, route, testing, deployment, AI-readiness, and browser acceptance documentation. Existing Cloudflare Pages build settings, SPA fallback, and frontend GitHub Actions workflow were verified; no deployment or paid resources were provisioned.

## Verification

- `npm test`: **18 passed, 0 failed**. These are unit tests with local fixtures for attempt recovery, idempotency, lookup sequencing, submission locking, transaction-history query construction/statuses, assistant stream parsing/cancellation/link validation, and conversation isolation.
- `npm run lint`: **passed**.
- `npm run build`: **passed** with TypeScript validation, same-origin API configuration, and reserved `.invalid` public Keycloak CI values.
- `git diff --check`: **passed**.
- Production source scan found no hardcoded localhost/loopback URLs in application source, HTML, or public assets. Localhost is limited to the development proxy configuration/example.
- Mocked Playwright browser smoke: **passed** for signed-out protected-route behavior, mock sign-in/dashboard error handling, logout, disabled assistant/merchant UI, and 375×812 horizontal-overflow checks. The temporary OIDC fixture was local/test-only; API calls returned 502 because the Java gateway was unavailable. No account data or balances were fabricated.
- Live registration, password recovery, Java/Keycloak integration, handle/transfer/funding journeys, transaction data/receipts, merchant payment, and active assistant use remain unverified. No financial operation was submitted. The GitHub Actions workflow validates frontend builds but does not deploy Pages.

## Outstanding blockers and limitations

- The 2026-12-10 contract review found no customer-facing merchant lookup/payment-destination route and no customer-facing Java AI façade route. See [AI assistant readiness](ai-assistant-readiness.md). Python-only conversation endpoints and the internal Java client are not browser contracts.
- Confirm the deployed Java gateway contracts and Keycloak configuration against the target environment. Account setup and financial journeys have unit coverage but still require authenticated browser and live test-environment verification.
- Verify Paystack callback configuration, same-origin/tab recovery, trusted backend verification, and resulting wallet refresh with an approved test account and test amount.
- Merchant payment stays disabled until Java publishes verified merchant-code lookup plus eligible wallet destination mapping and the resulting customer contract is deployed. The merchant-service `by-identifier` route is not exposed by the gateway and is not sufficient.
- AI chat/history/streaming stays disabled until Java publishes the authenticated façade contract, conversation ownership rules, citation authorization, retry/idempotency semantics, and cancellation/error behavior. The Python conversation API currently supports only private conversation/user-message CRUD, not assistant generation or streaming. The browser must never call the Python service or an external LLM provider.
- Cloudflare Pages is prepared but not deployed. A same-origin API proxy or HTTPS `VITE_API_BASE_URL`, exact Keycloak redirect URIs, CORS, and production environment values must be configured by the deployment owner.
- Local Vite served `/`, `/transactions`, and `/assistant` with HTTP 200 SPA fallbacks. The initial browser attempt with `identity.example.invalid` failed as expected; a temporary local mock OIDC provider then enabled limited protected-route, logout, disabled-feature, and responsive smoke checks. Local Keycloak (8180) and gateway (18080) were unavailable. No real sign-in, password reset, financial journey, or live integration was exercised.
- Browser-level auth, onboarding, responsive, and transaction acceptance checks remain outstanding; follow [browser acceptance](browser-acceptance.md) and [the manual MVP checklist](manual-mvp-checklist.md) only against a non-production environment.

## Exact continuation steps

1. Start the frontend, Java gateway, dependent test services, and Keycloak using the deployment-specific public client configuration. Run the manual login, direct-route, registration, onboarding, handle, transfer, funding-recovery, history, and receipt checks with designated test accounts.
2. Verify funding only with explicit approval and Paystack test mode. Check backend status and wallet/history after settlement; never treat a provider redirect as success.
3. Keep merchant actions hidden until verified merchant-code lookup returns the registered name and an eligible destination accepted by the payment contract. Add adapter tests and browser acceptance before exposing the route.
4. Have Java expose conversation create/list/read/delete and message endpoints through an authenticated customer-facing façade. Add assistant reply/streaming and citation contracts before promising those capabilities. Implement the production `AssistantClient` adapter only against Java, validate response schemas/citations, add fixture and authenticated integration tests, and only then inject the client into `/assistant`.
5. Configure Cloudflare Pages production URLs and Keycloak redirect URIs for `/`, `/transactions`, and `/assistant`; verify API proxy/CORS and SPA deep-link refresh in a preview deployment. Promote or roll back using Pages deployment controls; do not replay financial operations during rollback.
6. Before release, run `npm ci`, `npm test`, `npm run lint`, and `npm run build` with the actual public HTTPS production configuration. Confirm the deployment does not expose secrets and repeat the browser acceptance checks.

## Git/worktree handling

This sprint did not stage, commit, push, reset, or discard changes. Pre-existing staged, unstaged, and untracked work was retained. Only frontend-owned source and documentation were edited; Java, Python, infrastructure, and repository-level workflow files were not changed.

## Frontend files touched by the implementation sprint

Review these paths before staging; existing content in the pre-existing added/modified files has been preserved:

- `README.md`
- `src/App.tsx`, `src/App.css`, `src/main.tsx`
- `src/api/customer.ts`
- `src/auth/AuthPage.tsx`, `src/auth/AuthProvider.tsx`
- `src/assistant/AssistantPage.tsx`, `src/assistant/assistant.ts`
- `src/funding/Funding.tsx`
- `src/merchant/MerchantPayment.tsx`
- `src/shared/fundingAttempt.ts`, `src/shared/recipient.ts`, `src/shared/submissionLock.ts`, `src/shared/transaction.ts`
- `src/transfers/SendMoney.tsx`
- `src/transactions/TransactionHistory.tsx`
- `tests/assistant.test.ts`, `tests/fundingAttempt.test.ts`, `tests/recipient.test.ts`, `tests/submissionLock.test.ts`, `tests/transaction.test.ts`
- `docs/ai-assistant-readiness.md`, `docs/browser-acceptance.md`, `docs/deployment.md`, `docs/manual-mvp-checklist.md`, `docs/progress.md`

This is not a complete list of all pre-existing untracked frontend additions (for example, Vite configuration, Keycloak theme, assets, and initial components). Review those separately; no files were staged by this sprint.
