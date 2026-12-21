# Manual MVP browser checklist

Do not execute funding, transfer, or merchant payment submissions until the owner explicitly approves the specific test and provides suitable test accounts, wallet UUIDs, amounts and Paystack test-mode setup. Never use production funds. Registration and onboarding create records and should use a designated test account. Record transaction references and backend statuses without recording tokens, credentials or payment details.

## Preparation

1. Start the gateway, wallet dependencies and Keycloak; configure the frontend as described in the README and run `npm run dev`.
2. Confirm the Keycloak client allows exact frontend redirect URIs for `/`, `/transactions`, and `/assistant`, plus the exact frontend web origin. Configure the Paystack initialization callback to that same origin's `/` route, and confirm the backend is using the Paystack test environment. Verify any public callback/tunnel returns to the same browser origin: session storage does not cross origins or tabs.
3. Open the frontend in one browser tab. Keep that tab and its session storage throughout each unresolved attempt. Test at desktop width and a narrow mobile viewport. Check keyboard navigation, visible labels, responsive layout, and loading and error states.

## Login and customer setup

Password recovery was manually tested by the customer on November 25, 2026: the reset email arrived, the new password worked, the old password was rejected, and the used reset link was invalid. This is a customer-reported result; repeat in the target environment as needed. Mandatory email verification is deferred.

1. Open `/transactions` while signed out and confirm account data is not displayed. Sign in using the designated Keycloak test user; verify the requested route is restored and API requests are authenticated without inspecting or recording tokens.
2. For a designated new test user, use the **Complete your account** screen to enter a valid name and email. Verify the profile and NGN wallet appear after setup. Check blank and invalid email inputs without submitting a valid new profile. The active backend must return the distinct customer-not-registered code to show setup; verify that generic 404, denied and unavailable responses do not show it.
3. Verify wallet available, reserved and pending values match the backend and that an unavailable gateway produces a useful error rather than a fabricated balance.
4. Register an eligible handle. Check invalid length/characters and duplicate registration; verify the saved handle after refresh. Copy/share it and confirm the value contains only the handle.

## Funding — requires explicit approval

1. Check invalid, zero and over-precision amounts are rejected. With an approved amount, select **Continue to Paystack** once. Confirm the button is disabled while processing and the reference is shown.
2. Complete or abandon the test-mode checkout in the same tab. Confirm return to the same origin's `/`, backend status verification, and pending/failure/success display. A redirect alone must not imply success.
3. After backend-confirmed success, verify the wallet and recent history reload and match backend records. For a pending or uncertain result, use **Check status** or retry the same request as offered; do not start a new attempt until the reference is resolved. Test session expiration and sign-in during an unresolved attempt; confirm it is recovered for the same account.

## Send Money — requires explicit approval for financial submissions

1. Resolve a designated test handle and verify the registered name is displayed. Try an unknown handle and a self-handle; do not proceed unless the intended recipient is verified.
2. Change the handle while lookup is pending and after review; confirm any old lookup/confirmation is invalidated.
3. Enter an approved amount; confirm only the registered name/handle and amount appear before submitting once. The UI must not show the destination wallet UUID.
4. Verify pending, success or failure reflects the backend receipt, and that the balance and history change only after confirmed success. Check insufficient funds only with an explicitly approved test. For uncertain network results, retain the tab and retry the same attempt; confirm the same reference is used and only one backend transaction exists.

## Transaction history

1. Open **View transaction history**; check empty, loading and error states where applicable. Test next and previous pages, each supported status filter, and exact-reference search using an existing test reference.
2. Open a transaction's details and compare the displayed amount, status and timestamps with the backend response. Do not expose wallet UUIDs in the customer-facing view. A full final page may allow an empty next page because the endpoint has no total count.

## Merchant payment — blocked pending verified merchant lookup; requires explicit approval

1. Verify the customer UI does not expose a merchant payment route, merchant UUID input, or payment submission while the verified merchant-code lookup and destination contracts are missing.
2. After those contracts are deployed and the feature is explicitly enabled, validate inputs and check the confirmed merchant name and approved amount before submitting once.
3. Check backend-confirmed status, reference and the wallet/history after success. On an uncertain result, keep the tab and retry the same attempt; verify only one backend transaction exists.

## Assistant

1. Open `/assistant` while signed in and verify the Java-contract-unavailable state; the page must not call Python or external model providers.
2. After a Java assistant façade and authenticated adapter are deployed, verify conversation list/history ownership, new conversation creation, streamed response rendering, Stop, retry, citations and conversation switching with test-only fixtures and non-production accounts.


## Logout and session

1. Sign out, confirm protected pages no longer show account data, and sign back in as the same test user. Verify persisted backend data remains consistent.
2. With an unresolved approved attempt, expire the session using the test environment and confirm the app requests sign-in and preserves the attempt in the same tab and origin. Do not clear browser storage or open a new attempt while its result remains unknown.
