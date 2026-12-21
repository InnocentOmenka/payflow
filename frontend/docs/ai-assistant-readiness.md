# AI assistant frontend readiness

The authenticated `/assistant` route and an isolated, contract-injected chat interface are implemented. The live route is disabled because no customer-facing Java assistant façade route is available. The Python service now has private dual-token conversation create/read/delete and user-message endpoints, but its original chat route is not protected, it does not generate assistant messages or stream responses, and the Java gateway does not expose the conversation endpoints. The browser must not call Python directly. The UI currently makes no assistant API requests and displays no fixture-generated answers, citations, transactions, insights, disputes, or alerts.

## Proposed frontend approach

- The UI accepts an `AssistantClient` dependency for conversation history, new conversations, and streamed messages; the live route passes no client and stays disabled.
- Keep using existing React/Tailwind. The renderer creates React text/elements rather than injecting HTML, and rejects unsafe citation/Markdown links.
- Implement the production adapter only after the Java façade publishes authentication, endpoint, payload, streaming, retry/idempotency, and citation contracts. Attach it to the existing bearer-authenticated Java gateway only; never call Python or an LLM provider from the browser.
- Render conversation history only from the authorized server response. Draft text is local component state; conversation data is not persisted in browser storage.
- Display citations only from structured, server-authorized metadata, with validated URLs and transaction ownership checks in the Java façade.
- Treat dispute investigation and financial insights as explanatory views over authoritative Java-provided facts. Do not initiate transfers, refunds, reversals or dispute decisions from assistant output.
- Render risk alerts only when a distinct customer-authorized Java contract exists. Do not expose admin risk-decision data in customer UI.

## Contract status checked 2026-12-10

- Python conversation operations currently include `POST /api/v1/conversations`, `GET /api/v1/conversations/{id}`, `DELETE /api/v1/conversations/{id}`, `POST /api/v1/conversations/{id}/messages` (user role only), and `GET /api/v1/conversations/{id}/messages`. They require service/delegation authorization and request binding and are private; they are not browser contracts.
- The Java wallet service contains an internal `ConversationClient` helper, but no customer-facing controller wires it and the API gateway has no `/api/v1/conversations` route.
- Assistant generation, server-persisted assistant messages, streaming, knowledge citations, and customer-facing Java authorization/schemas remain unavailable.
- Merchant payment is separately blocked: the merchant service has a `by-identifier` route, but the API gateway does not expose the merchant service, the route is not a verified customer lookup contract, and it does not provide an eligible wallet-service destination.

Do not configure the frontend against the Python conversation endpoints or the internal merchant service. Keep both live features disabled until Java publishes the authenticated browser-facing contracts and destination/ownership rules.

## Contracts required before live integration

The Java/API gateway team must agree the authentication and authorization rules, request/response schemas, conversation ownership and pagination, streaming framing and event ordering, cancellation, citation structure and access checks, dispute eligibility/evidence/status model, insight source/time-window/currency metadata, customer alert visibility, error/rate-limit behavior, retention and audit requirements.

The Java service should call the Python service privately with only the minimum authorized context. The Python contract must define versioning, structured streamed output, model/provider errors, timeouts and cancellation. The browser must never receive Python or model-provider credentials or connect directly to those services.

## Enabling checklist

1. Agree and publish Java customer-facing contracts for conversation list/create/history and streaming.
2. Define conversation ownership, user-message request IDs and retry semantics, cancellation, rate limits, retention, and safe error behavior.
3. Define citation metadata and ensure every linked source is authorized for the current customer.
4. Implement an adapter behind `AssistantClient`, using the existing authenticated Java gateway client pattern and no cross-origin provider credentials.
5. Add adapter tests against an explicit contract fixture, then authenticated browser tests against a non-production Java environment.
6. Only then inject the adapter into `/assistant`; keep the disabled state until every required contract is deployed.
