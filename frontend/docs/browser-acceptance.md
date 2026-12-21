# Frontend browser acceptance

Run these checks against a configured test deployment with a designated Keycloak user and test wallets. Use the same browser tab and origin for any funding or transfer attempt that needs recovery. Do not use production funds or perform a financial action without explicit approval.

## Responsive and navigation

- Check dashboard, transaction history, assistant-unavailable page and account setup at desktop width and a narrow mobile viewport. No merchant payment route/action should be exposed.
- Confirm controls wrap without horizontal page overflow, tables can scroll horizontally, and every input/button remains reachable by keyboard.
- Open `/transactions` directly and refresh; the app should load and enforce authentication before showing account data.
- Sign out, then open a protected deep link; no customer or transaction data should be visible while signed out.
- Confirm Keycloak registration/login/logout redirects return to the same origin. On sign-in, verify password recovery only if the realm has “Forgot password?” enabled.
- Open `/assistant`; the authenticated page must show the contract-unavailable message and must not issue browser requests to Python or model-provider hosts.

## Handle and transfer

- Register an eligible handle; check blank, too-short, too-long and invalid-character inputs.
- Reload and confirm the registered handle is shown. Copy it and, where supported, share it; confirm the copied/shared value is the handle, not a wallet identifier.
- Resolve a known test handle and verify the registered display name is shown. Test unknown, self and unavailable-service cases without attempting a transfer.
- Start a lookup, change the input before it completes, and confirm the old response cannot enable review or confirmation.
- Change the recipient after lookup/review; confirm the prior confirmation is invalidated and the new handle must be resolved again.
- With explicit approval and a test wallet, review the verified recipient name and amount, submit once, and check the returned status. On an uncertain result, retry only the same saved attempt and idempotency key.

## Funding and transactions

- Check funding amount validation, pending state, callback in the same tab/origin, and backend status verification. A redirect is not success.
- For a test payment, verify the dashboard refreshes only after backend-confirmed success. Do not start another attempt while an earlier result is unresolved.
- Check history empty/loading/error states, supported status and exact-reference filters, and previous/next pagination using known test references.
- Open transaction details and compare displayed fields to the authenticated backend response. The backend provides no total-count guarantee, so a full last page can be followed by an empty page.
- Print a transaction receipt and confirm only the receipt is included in print output.

## Accessibility and errors

- Tab through each journey; confirm visible focus, associated form labels, and announced `status`/`alert` messages.
- Exercise API unavailable, authorization denied, lookup not found, and retry states with non-financial test conditions.
- Confirm no error path fabricates a balance, recipient, transaction, or successful payment.

## 2026-12-10 smoke results

**Mocked browser smoke only; not a live integration test.** A temporary local OIDC mock returned a test identity, while the Java gateway was unavailable and API requests returned 502. No real credentials, production services, financial submissions, Paystack checkout, Python service, or external LLM provider were used.

- Signed-out direct navigation to `/transactions` showed the sign-in screen without account data.
- The mocked sign-in route showed the authenticated dashboard; unavailable API data remained errors, wallet actions were disabled without a backend wallet, and no balance was fabricated.
- The authenticated `/assistant` route showed its disabled-contract state and made no Python/provider requests. An unknown `/pay-merchant` route fell back to the dashboard with no merchant payment UI.
- Sign-out returned to the signed-out screen and hid protected content.
- At 375×812, the sign-in, dashboard, and assistant pages had no horizontal document overflow.
- Vite served `/`, `/transactions`, and `/assistant` as SPA routes. Cloudflare Pages itself was not deployed or exercised.

Registration completion, password reset, live dashboard data, handle registration/lookup, transfers, Paystack recovery, transaction receipts with backend data, enabled merchant payments, and enabled assistant streaming remain unverified. Run the checklist above against the appropriate non-production services when available.
