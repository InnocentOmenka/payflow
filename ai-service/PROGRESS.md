# Progress

- Existing AI-01 foundation and offline cost estimator retained; previous baseline: 49 passing tests.
- Integration, authorization, persistence/retention and streaming contracts published as proposed targets. Existing endpoints remain unauthenticated and private; do not deploy as production authorization.
- Authorization, persistence, streaming, RAG, workflows and retention cleanup remain to be implemented and verified.

## 2026-12-10 implementation batch

- Added a two-token asymmetric JWT verification component with issuer, audience, expiry, nbf (service), caller, scopes, request binding and delegation lifetime checks. This component is **not wired to HTTP routes**, has no JWKS loader or replay store, and does not secure existing endpoints.
- Added SQLAlchemy conversation/message models, owner-filtered lookup and soft deletion, and an initial Alembic migration. These are **not wired to HTTP routes or a PostgreSQL connection**; cleanup, message writes, summaries and operational persistence remain outstanding.
- Unit tests use generated RSA keys and SQLite. PostgreSQL integration has not been tested. Offline migration SQL generation succeeded. Regression suite: 59 passed.
- Streaming and all later features remain outstanding. Existing service must remain private and is not production ready.

## Protected conversation API batch

- Added dual-JWT verification for conversation routes using separately configured local trusted public JWKS files, explicit caller identity and required capabilities. Existing chat and usage endpoints remain unauthenticated; service remains private.
- Added configured PostgreSQL engine and authenticated create/read/soft-delete conversation and user-message endpoints. Ownership is applied in lookups; cross-customer and cross-tenant tests use SQLite and generated test keys.
- 60 tests pass. PostgreSQL integration, live key rotation, replay protection, streaming, assistant replies, physical deletion and retention cleanup remain outstanding. No real database or provider was contacted.

## Retention and retrieval primitives

- Added an in-process scheduled bounded conversation and message cleanup worker with retry on the next interval. SQLite tests cover expiration, soft deletion, batch limits and rollback. Cross-store cleanup and backup erasure remain unimplemented.
- Added an embeddings provider protocol and tested cosine similarity; no embeddings model, semantic index or RAG is implemented.
- Applied migration 0001 to an explicitly disposable loopback PostgreSQL 17 container and verified its revision; container was stopped and removed. No PostgreSQL concurrency or API integration tests were completed.
- Full regression: 66 passed. No assistant generation, streaming, replay prevention, sanitization, classification or investigation tools were implemented. Existing chat remains unauthenticated; do not expose it. No live LLM call made. Docker image build and execution not verified.

## Authenticated conversation reply batch

- Added authenticated owner-scoped reply and buffered SSE endpoints, durable reply idempotency, and one-use delegation records for reply endpoints. Migration 0002 is required; PostgreSQL migration 0002 and concurrency are not integration-tested. Existing CRUD remains without replay protection.
- The injected mock provider is tested; customer text is blocked from the existing external provider. No production-safe customer provider, automatic sensitive-data redaction, real incremental streaming, summarization, classification, embeddings model, search or RAG exists. The budget uses a byte proxy, not an exact tokenizer. Abrupt termination can leave pending idempotency records.
- Regression suite: 66 passed, including mocked reply, buffered SSE, retry, replay, ownership and timeout checks. No real provider request was made.

## Streaming, PostgreSQL and retrieval batch

- Implemented incremental SSE for explicitly customer-safe streaming providers, completion-only persistence, SSE error events and cancellation cleanup. OpenAI-compatible adapter parses incremental SSE and rejects incomplete streams; it is still blocked for customer conversations. Tests use mock transport and mock provider; no live LLM call.
- Migration 0002 applied to disposable PostgreSQL 17. A concurrent two-worker idempotency race and cross-customer ownership test passed. The disposable container was removed. This does not cover all database failure modes or concurrent message writes.
- Added in-memory semantic search with customer/tenant filtering, optional shared filtering, fake embeddings and bounded overlapping text chunking. This is not ChromaDB, a Sentence Transformers adapter, PDF ingestion, or RAG.
- Summarization, classification/sentiment, ChromaDB, PDF, RAG and production-safe customer provider remain outstanding. Full regression includes an opt-in PostgreSQL test skipped by default.

## Classification and retrieval prototype batch

- Implemented a protected classification endpoint with Pydantic outputs, LLM and local-only Hugging Face adapters, and review flags for uncertain/sensitive results. Fake providers and synthetic fixtures tested. No human queue, actual model evaluation, or real Hugging Face model tested. `transformers` is not installed; provider is disabled by default.
- Added local-only Sentence Transformers embedding adapter (fake-tested, dependency/model not installed), pypdf extraction with page metadata and limits, private PDF chunk/embedding indexing primitive, mock-tested Chroma adapter and owner-scoped semantic retrieval, plus a mock-tested grounded-answer primitive with citation checks and insufficient-evidence handling. pypdf was installed and locked; no models downloaded. These components are not wired into an authorized RAG API or PostgreSQL-backed document ownership and deletion/retention. Chroma and Sentence Transformers are not installed or live-verified. Prompt instructions and citation validation do not guarantee resistance to prompt injection or answer correctness.
- Conversation summarization, model-aware token counting and workflows remain outstanding. Complete regression: 79 passed, one opt-in PostgreSQL test skipped; warning from Starlette test client. No live LLM requests.

## Private RAG API batch

- Added protected private page-text document creation, metadata lookup, deletion and RAG answer endpoints. Database owner/tenant filters are applied before similarity scoring; citations are validated and document visibility rechecked. PostgreSQL stores document chunks and vectors, not Chroma, and existing retention cleanup physically deletes both after soft deletion or expiry. User pages are not a PDF upload.
- Synthetic end-to-end tests use SQLite, injected mock embeddings and provider, and authorization dependency overrides; they cover cross-customer and tenant denial, insufficient evidence, citations, deletion, cleanup and blocked external provider. This does not verify real JWT integration for the new routes or PostgreSQL migration 0003/concurrency. Offline migration SQL generation succeeded.
- Full suite 81 passed, 1 opt-in PostgreSQL test skipped. External customer-data processing remains disabled. Shared knowledge, model downloads, production evaluation, PDF upload, Chroma lifecycle, replay protection on these routes, summarization and model-aware token counting remain outstanding.

## Customer assistant (milestone 3, Python side) — 2026-12-16

- Added `POST /api/v1/assistant/turn`: stateless RAG + tool-calling step for the Java façade, authenticated by a shared service token (constant-time compare, ≥32 chars). Tool results reach the external provider only with `PAYFLOW_AI_ASSISTANT_ALLOW_EXTERNAL_PROVIDER=true`.
- Retrieval over 7 help articles (17 passages) with a dependency-free hashing embedder; citations are checked against supplied passages.
- Three allowlisted read-only tools with Pydantic-validated arguments; agent loop bounded at 3 tool rounds.
- Shared provider-error mapping (`to_api_error`) now used by chat and assistant; `complete_with_tools` added to the OpenAI-compatible provider.
- Eval harness `payflow-ai-eval` with 20 cases; scoring unit-tested offline. No live eval run yet (spends quota; needs approval).
- Full suite: 105 passed, 1 skipped. Design and learning notes: `docs/assistant.md`.
- Live eval (gpt-oss-20b, Groq): runs 4/20 (rate-limited) → 19/20 → 18/20 (stricter eval v2) → 19/20. Fixes: hyphen normalisation, retrieval floor 0.10, grounded-steps and citation prompt rules. Open: Pidgin replies after tool calls. Full history in docs/assistant.md.
