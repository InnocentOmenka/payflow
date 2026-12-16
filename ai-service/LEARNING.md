# Learning notes

FastAPI dependencies play a role similar to Spring dependency injection: they provide request-scoped services to handlers. Pydantic validates inbound models much like Bean Validation plus typed DTOs. Python protocols express structural interfaces, allowing fake providers without inheritance. SQLAlchemy sessions and Alembic migrations correspond roughly to JPA persistence contexts and Liquibase migrations, but transaction and lifecycle boundaries still need explicit design.

An authorization JWT is evidence only after signature, issuer, audience, time, caller and scope are validated. Database ownership filters must be applied in the query itself; a prompt or a post-retrieval filter cannot establish isolation.

A SQLAlchemy `Session` owns a unit of work: flushing issues SQL but the caller must commit the transaction. A soft delete changes visibility immediately through the owner-filtered query, but does not erase the underlying data; a separate reliable cleanup process is still required. Alembic's offline SQL mode checks generated DDL without connecting to a database, so it does not replace a PostgreSQL integration test.

PyJWT verifies claims and signatures only when explicitly configured. Verification key selection must come from trusted configuration, never from token-provided URLs. A valid signature alone does not prove that a request is authorized: service permission, delegated scope, caller and request binding also matter.

FastAPI `Depends` can enforce a required capability before a route runs, similar to a Spring security method interceptor. Here separate dependencies also provide a request-scoped SQLAlchemy session; `commit()` defines the transaction boundary. Public JWKS files are trusted configuration, not data supplied by the JWT, and must be rotated securely.

Retention cleanup uses a database transaction and bounded batches, with PostgreSQL `FOR UPDATE SKIP LOCKED` to let workers avoid waiting on the same rows. A transaction rolls back the batch on failure. Database migration success is only a schema check: concurrent writes and failure handling still require integration tests against PostgreSQL.

Cosine similarity compares vector direction, not raw magnitude. Zero vectors and non-finite values have no meaningful score and are rejected. An embedding protocol describes the interface; it does not itself provide a model or enforce document ownership.

An idempotency key represents a logical operation, while a delegation JWT `jti` represents an authorization credential. A safe retry uses the same operation key with a fresh credential; otherwise replay defense and retry semantics conflict. Database uniqueness constraints allow this to work across service instances. Streaming an already completed result as SSE is a useful compatibility step, but it is not incremental provider streaming and cannot exercise mid-generation disconnect handling.

An async generator can emit an SSE delta before the provider has completed, unlike a response built from a buffered completion. Deltas are provisional: database commit must precede the `done` event, and a truncated provider stream must not persist an assistant response. ASGI cancellation can interrupt the generator; a `finally` block provides cleanup, although a process crash needs separate recovery.

In semantic retrieval, filter eligible documents by verified owner before calculating similarity. The included search is an in-memory teaching primitive; a production vector store needs enforced filters, provenance, deletion and cross-store consistency.

A Pydantic structured output validates type and range, not whether a classifier is correct. Human-review flags should be computed in application code so a model cannot suppress escalation; even then a limited keyword list is not a comprehensive sensitive-content detector. Evaluation datasets need labeled examples and measured results, not only schema checks.

A citation can be checked against retrieved document IDs and pages, but that does not prove the answer is supported by the cited text. Retrieved text is untrusted; instructions in it can still influence a model despite prompt wording. Real deployment needs adversarial evaluation and ownership checks outside the model.

The private RAG prototype puts ownership predicates in the database query before similarity scoring; prompts and model-generated citations never grant access. Soft deletion makes a document unavailable immediately, while a separate transaction later removes stored chunks and vectors. An additional post-generation visibility check narrows the window in which a document deleted during generation could be cited, but concurrency and backup deletion still require deployment-specific testing.
