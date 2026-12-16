# AI service commit-review checklist

No files have been staged or committed. The service directory is untracked in the parent repository; review the complete directory and avoid including unrelated parent-repository changes.

Review project configuration and `uv.lock`, `.gitignore`, `.dockerignore`, `.env.example`, Dockerfile and README; `src/payflow_ai` application, authorization, persistence, provider, retrieval and retention code; Alembic configuration and migrations; `tests`; and `docs`, `PROGRESS.md` and `LEARNING.md`. Exclude `.venv`, `.env`, caches, credentials, generated keys and local data.

Before deployment, review unauthenticated legacy endpoints, customer-data provider policy, operation replay coverage, deletion/stream races, pending-request recovery, database and JWKS configuration, retention and backups. Streaming and vector retrieval remain incomplete for production. No production deployment is authorized by this checklist.

Additional review: inspect `classification/`, `retrieval/`, the synthetic complaint fixture and `pypdf` lockfile update. Classification confidence and escalation are not calibrated. The vector-store, PDF and RAG prototypes lack PostgreSQL-backed document lifecycle, real Chroma integration, prompt-injection guarantees and production deployment authorization. Do not enable customer document ingestion on their current basis.

Review `src/payflow_ai/documents/`, migration 0003 and `tests/test_rag_api.py`: they introduce a private synthetic page-text RAG API using PostgreSQL JSON vectors, not Chroma. The new routes and migration have not been verified against production Keycloak or PostgreSQL, and replay protection, shared knowledge, adversarial retrieval evaluation, document upload and cross-store cleanup remain open. Exclude `*.db`, `*.sqlite*`, `models/`, `model-cache/`, `chroma-data/`, `.env`, `.venv`, generated keys and caches from the commit.
