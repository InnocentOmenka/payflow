# PayFlow

A Naira (NGN) digital wallet with an AI customer assistant. Customers fund a
wallet, send money to each other and pay merchants. An assistant answers
questions about their own account using read-only tools. It is an MVP built to
show core system design ideas: a double-entry ledger, idempotency, the
transactional outbox, rate limiting, a stateless gateway and safe tool use by an LLM.

```mermaid
flowchart LR
  B[React app] -->|PKCE login| K[Keycloak realm payflow]
  B -->|Bearer token| G[API gateway :8088]
  G --> W[Wallet service :8087]
  G -. rate limits .-> R[(Redis)]
  W --> D[(PostgreSQL: ledger)]
  W --> R
  W -->|outbox| Q[Kafka, optional]
  W -->|customer-scoped tools| A[AI service :8095]
  A --> L[LLM: Groq]
```

| Part | Tech | Job |
|---|---|---|
| `services/api-gateway` | Spring Cloud Gateway | Checks tokens, rate-limits, forwards to the wallet |
| `services/wallet-service` | Spring Boot, PostgreSQL | Customers, wallets, ledger, funding, transfers, Guardian risk rules |
| `ai-service` | Python, FastAPI | Assistant: retrieval over help docs plus wallet tools |
| `frontend` | React, Vite | Customer web app |
| `shared/*` | Java | Token validation and rate-limit code used by both Java services |

Money moves only with the fake payment provider or Paystack test mode. No real money.

## Run it locally

Needs Java 21, Docker, Python with `uv`, and Node. The full steps are in the
[runbook](docs/operations/runbook.md#full-local-demo-everything-together). In short:

```sh
docker compose --env-file .local-private/payflow.env up -d      # Postgres, Redis, Keycloak
python3 infra/scripts/run-local.py wallet  --env-file .local-private/payflow.env
python3 infra/scripts/run-local.py gateway --env-file .local-private/payflow.env
(cd ai-service && uv run payflow-ai)
(cd frontend && npx vite)
python3 infra/scripts/payflow-demo.py setup   # demo users and email settings
python3 infra/scripts/payflow-demo.py smoke   # end-to-end check
```

## Test

```sh
mvn -B -ntp verify                 # Java (uses Testcontainers, needs Docker)
(cd ai-service && uv run pytest)   # AI service
(cd frontend && npm test)          # frontend
```

More: [docs](docs/README.md), [API](docs/api/api-reference.md),
[AI service](ai-service/README.md), [frontend](frontend/README.md).
