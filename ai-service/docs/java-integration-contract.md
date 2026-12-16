# Java integration contract (proposed, not yet implemented)

Java authenticates the browser, verifies ownership and provides minimized, authorized data. Python is private, has no financial authority, and never queries financial databases. See [authorization](authorization-contract.md) for the two JWTs. Final facade client ID, scope names, signing keys and Java endpoints require coordination.

Existing endpoints: `GET /api/v1/health`, `GET /api/v1/ready`, `POST /api/v1/chat` with `{ "question": "..." }`, and `POST /api/v1/usage/estimate` with token counts and rates per million. Existing chat returns `answer`, `model`, `usage` and `correlation_id`; existing errors contain `code`, `message`, `correlation_id` and optional `details`. See generated OpenAPI for the authoritative implemented schema.

Target conversation lifecycle: create, list, read, append messages, and delete, all scoped by verified customer and optional tenant claims. IDs supplied by callers select resources only; they do not establish ownership. Intended message roles are system, user and assistant; only trusted application code supplies system messages. Responses should include a conversation ID, messages and UTC timestamps. Detailed endpoint shapes remain pending implementation and must be versioned before Java integration.

Proposed read-only Java operations: transaction status/details, wallet balance context, authorized transaction history, dispute evidence, verified aggregates, and customer-safe Guardian reason codes. Each operation must independently validate service identity, delegation, ownership, operation and resource. Tool arguments are typed and allowlisted, not URLs or SQL. Return minimized structured fields and provenance; use synthetic fixtures until Java contracts exist. Never persist raw financial responses or send raw sensitive records to an external model. No payment, transfer, refund, withdrawal or risk-decision tools.

Planned errors include authentication failure (401), insufficient scope (403), concealed resource absence (404), validation (400), provider failure (502/503/504), and replay rejection. Existing error envelope applies; final codes will be published when implemented.

## Implemented conversation API (2026-12-10)

These endpoints require both tokens and `X-Correlation-ID`; the signed `request_id` must match the correlation ID. Configure both trusted public JWKS files and PostgreSQL before use. Missing auth configuration returns 503 `AUTH_NOT_CONFIGURED`; missing or invalid tokens, request mismatch or missing scopes return 401 `UNAUTHENTICATED`; missing database configuration returns 503 `DATABASE_NOT_CONFIGURED`. Other owners' resources return 404 `NOT_FOUND`.

- `POST /api/v1/conversations` (`ai:conversation:write`): no body; 201 `{id, created_at, expires_at}`.
- `GET /api/v1/conversations/{id}` (`ai:conversation:read`): 200 same shape.
- `DELETE /api/v1/conversations/{id}` (`ai:conversation:delete`): 204; soft deletion immediately hides the resource, but physical cleanup is not yet implemented.
- `POST /api/v1/conversations/{id}/messages` (`ai:conversation:write`): `{ "content": "..." }`, 201 `{id, role, content, created_at}`. Only user messages can be created by callers; no model call occurs.
- `GET /api/v1/conversations/{id}/messages` (`ai:conversation:read`): array of at most 100 messages ordered by timestamp and ID; pagination is not implemented.

The original chat and usage endpoints remain unauthenticated and must remain inaccessible outside a private trusted environment. The conversation API does not yet support assistant generation, streaming, summaries or durable deletion cleanup. Static public JWKS files require operational rotation; network JWKS fetching is not implemented.

## Conversation replies (implemented; mock/local provider only)

`POST /api/v1/conversations/{id}/reply` accepts `{ "content": "general question" }`. Require service JWT, delegation JWT, `X-Correlation-ID`, and `Idempotency-Key` (1–128 printable ASCII characters). The signed delegation must contain `scope` with both `ai:chat` and `ai:conversation:write`, and `operation: "conversation:reply"`; its `request_id` must equal the correlation ID. Response: `{ "answer": string, "model": string, "usage": { "input_tokens": integer, "output_tokens": integer, "total_tokens": integer, "available": boolean } }`.

Delegation `jti` is consumed once on reply operations; replay returns 409 `REQUEST_REPLAYED`. To retry a completed request, issue a fresh delegation with a new `jti` and use the same idempotency key and content. The cached response is returned without a second provider call. Different content under that key gives 409 `IDEMPOTENCY_CONFLICT`; pending or failed operations return 409 `REQUEST_IN_PROGRESS`. Failed requests need a fresh idempotency key and new delegation. Replay protection is not yet applied to other conversation routes. The existing OpenAI-compatible external provider is deliberately rejected for customer conversation replies (`CUSTOMER_PROVIDER_DISABLED`, 503). An injected trusted local/mock provider must explicitly declare `customer_data_safe = True`; that declaration is a deployment trust decision, not automatic redaction. No external customer data processing is enabled by this implementation.

Context uses a bounded recent history and a conservative UTF-8 byte proxy for input token budget, configured with `PAYFLOW_AI_CONVERSATION_INPUT_BUDGET` (default 12000). This is not a model-specific tokenizer or a guaranteed provider token limit. Output limits remain provider configuration. PostgreSQL migration 0002 is required. Cancellation or errors before completion do not persist the user or assistant turn, and the request remains failed; abrupt process termination may leave pending requests requiring operator intervention.

Streaming update: `/reply/stream` now emits incremental deltas when the trusted provider supports streaming, rather than waiting for a full reply. The API still blocks the external provider for customer requests. After `start`, treat all deltas as provisional until `done`; `error` indicates failure and partial content must not be treated as persisted. See the streaming contract for details.

## Complaint classification (implemented; private, non-authoritative)

`POST /api/v1/classifications/complaints` requires the two existing JWTs and delegated scope `ai:classify`; body is `{ "text": "synthetic complaint" }` (1–2000 characters). A configured trusted local classifier returns `{ "category": "transaction|transfer|account_access|dispute|fraud|other", "sentiment": "positive|neutral|negative|mixed|unknown", "urgency": "low|medium|high|unknown", "confidence": 0.0, "human_review_required": true, "escalation_reasons": ["low_confidence", "sensitive", "high_urgency", "unknown"] }`. Confidence and returned classes are model estimates, not financial decisions. Sensitive text, fraud/dispute category, high urgency, unknown output or confidence below the configured threshold triggers a review flag; it does not create or notify a human work queue. Missing configuration returns 503 `CLASSIFIER_NOT_CONFIGURED`; invalid provider output returns 502 `CLASSIFIER_ERROR`. Existing request-binding rules apply; replay prevention is not implemented for this endpoint.

`PAYFLOW_AI_CLASSIFICATION_PROVIDER` defaults to `disabled`; `huggingface` requires an existing local model directory and separately installed `transformers`; `llm` only accepts an injected provider explicitly marked customer-data-safe. `PAYFLOW_AI_CLASSIFICATION_MODEL_PATH` selects the local model and `PAYFLOW_AI_CLASSIFICATION_CONFIDENCE_THRESHOLD` sets review threshold. External customer-data processing remains disabled. No model is downloaded automatically. The Hugging Face adapter returns unknown urgency and therefore requests human review.

No document, search or RAG HTTP API is implemented. Retrieval components are internal prototypes and must not be treated as a Java integration contract yet.

## Private document RAG (implemented prototype)

This section supersedes the earlier statement that no RAG API exists. All routes require the service and delegation JWTs, correlation header and configured private PostgreSQL database (migration 0003). The caller cannot provide an owner: customer and tenant come from verified claims. An explicitly injected customer-safe embedding provider and model provider are required; no production embedding provider is configured automatically, and the external LLM adapter is blocked.

- `POST /api/v1/documents`, scope `ai:document:write`: `{ "pages": [{ "page": 1, "text": "synthetic page text" }] }`. Returns 201 `{ "id", "created_at", "expires_at" }`. Pages are extracted text, not PDF uploads. Maximum 10 unique page numbers, bounded request body and 30-day expiry. The service stores page chunks and embeddings in PostgreSQL.
- `GET /api/v1/documents/{id}`, scope `ai:document:read`: returns metadata, or concealed 404 for another owner, deletion or expiry.
- `DELETE /api/v1/documents/{id}`, scope `ai:document:delete`: 204 on success, with immediate exclusion from retrieval and asynchronous physical cleanup.
- `POST /api/v1/rag/answers`, scopes `ai:document:read` and `ai:chat`: `{ "question": "..." }` returns `{ "answer": "...", "citations": [{ "document_id": "...", "page": 1 }], "insufficient_evidence": false }`. Only unexpired, undeleted chunks owned by the verified customer and tenant are eligible; low-similarity or absent evidence returns an insufficient-evidence response. The implementation supports at most 1000 eligible chunks and returns `RETRIEVAL_LIMIT` (503) beyond that. It validates citations against selected sources and rechecks cited document visibility after generation.

`EMBEDDINGS_NOT_CONFIGURED` and `CUSTOMER_PROVIDER_DISABLED` are 503; provider or citation failures return `RAG_ERROR` (502). Private request data must be synthetic or otherwise approved for the explicitly injected local providers. Prompt instructions and citation checks do not prove factual grounding or defeat prompt injection. There is no shared knowledge-base ingestion, Chroma-backed retrieval, PDF upload, replay enforcement on these routes, or production RAG evaluation yet.
