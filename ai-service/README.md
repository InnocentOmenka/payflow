# PayFlow AI service

Internal Python service for PayFlow's AI features. Milestone AI-01 is the foundation only: a versioned FastAPI process, configuration, structured logs, a mocked OpenAI-compatible provider, and one local chatbot endpoint.

This process has no financial authority. It does not connect to PostgreSQL, Redis, Kafka, or Keycloak. It cannot move money, and it must not be published on a public address. The Java services remain the system of record. Guardian remains the risk authority.

## Architecture

```
Client (local curl, or later a private Java façade)
        |
        |  POST /api/v1/chat
        v
FastAPI route  ->  ChatService  ->  LlmProvider
                       |                |
                       |                +-- OpenAiCompatibleProvider (httpx)
                       |                +-- test fake / httpx.MockTransport
                       |
                       +-- fixed system prompt
```

The HTTP models are separate from the provider models. The route accepts a question and returns an answer plus token counts. The provider adapter is the only code that knows the OpenAI chat-completions JSON.

Groq is the initial provider because its API is OpenAI-compatible (`https://api.groq.com/openai/v1/chat/completions`). The model name is configuration, not code. The default model is `openai/gpt-oss-20b`, which is on Groq's developer plan. `llama-3.3-70b-versatile` was shut down for developer accounts on 2026-08-16.

There is no LangChain, LangGraph, vector database, or MCP client in this milestone.

### Java equivalents

| Python in this service | Java / Spring Boot in PayFlow |
| --- | --- |
| `pyproject.toml` | `pom.xml` |
| `uv.lock` | A locked dependency set. Maven pins versions in the POM; uv pins the whole resolution in the lock file. |
| `uv sync` | Resolve dependencies and build the local classpath. |
| `.venv` | A private toolchain for this module, instead of whatever JDK happens to be first on `PATH`. |
| FastAPI | Spring Web MVC. Routes are functions instead of `@RestController` classes. |
| Pydantic request model | A Java record plus Bean Validation (`@NotBlank`, `@Size`). |
| `Settings` (`pydantic-settings`) | `@ConfigurationProperties`. `PAYFLOW_AI_LLM_MODEL` is the same idea as `${payflow.ai.llm.model}`. |
| `ContextVar` correlation id | SLF4J MDC set by `TrafficConfiguration`. |
| `CorrelationMiddleware` | The correlation `OncePerRequestFilter`. |
| `register_exception_handlers` | `@RestControllerAdvice` in `ApiErrors`. Clients receive a `code`, not an exception class or a provider body. |
| `LlmProvider` protocol | `PaystackProvider`. Tests supply a fake, the way wallet tests supply `FakePaystack`. |
| `httpx` | Spring `RestClient`. |
| `TestClient` | `MockMvc`. |
| Pytest | JUnit. |
| `app.state` | The Spring context: one process-wide provider, created at startup and closed on shutdown. |

FastAPI runs on an asyncio event loop. A Spring MVC controller usually occupies one Tomcat thread per request. `async def complete` waits for Groq without holding a worker thread. That difference becomes important when the next milestone adds streaming.

## Python version

The machine has Python 3.15 and Python 3.12. This service is pinned to **3.12**.

3.12 is the version the current HTTP, validation, and later AI libraries publish wheels for. 3.15 is newer than that ecosystem. Pinning it now would make a later embeddings or evaluation milestone fail at install time. The constraint lives in `requires-python` and `.python-version`, the same way the Java build is pinned to JDK 21 rather than a preview JDK.

## Setup

From `ai-service`:

```sh
uv python pin 3.12
uv sync --all-groups
```

`uv python pin` records the interpreter. `uv sync --all-groups` creates `.venv`, installs the locked runtime and test dependencies, and installs this project in editable mode. The first `uv lock` (already reflected in `uv.lock`) resolves versions. Commit the lock file when the project is committed; do not commit `.venv` or `.env`.

Copy the example environment only when you intend to run the process:

```sh
cp .env.example .env
```

Leave `PAYFLOW_AI_LLM_API_KEY` empty until a live call is approved. The service also reads `GROQ_API_KEY` when the PayFlow variable is unset. A value in `PAYFLOW_AI_LLM_API_KEY` wins.

## Run

```sh
uv run payflow-ai
```

The process listens on `127.0.0.1:8095`. That default is deliberate. The service has no authentication of its own. A container is the exception: the image sets `PAYFLOW_AI_HOST=0.0.0.0` because a container cannot be reached through its loopback interface from the host. Publish that port only on a private network.

Interactive API docs are enabled when `PAYFLOW_AI_ENVIRONMENT` is `local`, `test`, or `development`:

```text
http://127.0.0.1:8095/api/v1/docs
```

They are switched off for any other environment, including `production`.

Do not point the React app at this process. The browser must keep calling the Java gateway. A Java façade can call this service later, on a private network, with an approved contract.

## Tests

```sh
uv run pytest
```

Provider tests use `httpx.MockTransport` or an in-memory fake. They do not call Groq. Pytest clears `PAYFLOW_AI_*` and `GROQ_API_KEY` for the duration of the run so a developer key in the shell cannot turn a test into a live request.

## API

Base path: `/api/v1`.

Every response includes `X-Correlation-ID`. An incoming id is kept when it matches `[A-Za-z0-9_-]{8,64}`, which is the same rule as the Java correlation filter. Anything else is replaced with a UUID.

### `GET /api/v1/health`

Liveness. This does not check Groq.

```json
{"status": "up", "service": "payflow-ai", "version": "0.1.0"}
```

### `GET /api/v1/ready`

Readiness. Configuration only. It does not send a live model request.

```json
{"status": "ready", "checks": {"model": "ok", "credentials": "ok"}}
```

Missing credentials return HTTP 503 and `"status": "not_ready"`. The body does not contain the key.

### `POST /api/v1/chat`

```json
{"question": "What is a PayFlow wallet?"}
```

```json
{
  "answer": "...",
  "model": "openai/gpt-oss-20b",
  "usage": {
    "input_tokens": 24,
    "output_tokens": 40,
    "total_tokens": 64,
    "available": true
  },
  "correlation_id": "..."
}
```

`question` is required, must contain non-whitespace text, and must be at most 2,000 characters. Unknown JSON fields are rejected. The caller cannot select a model.

`usage.available` is `false` when the provider omits token counts. The numeric fields are then zero and must not be treated as a measured cost.

### Errors

```json
{
  "code": "INVALID_REQUEST",
  "message": "Request validation failed.",
  "correlation_id": "...",
  "details": [{"field": "question", "message": "Question must not be blank."}]
}
```

`details` is present for validation errors only. Submitted values are not copied into the body.

| HTTP | `code` | When |
| --- | --- | --- |
| 400 | `INVALID_REQUEST` | Malformed JSON, failed validation, or a body over 16 KiB. |
| 404 | `NOT_FOUND` | Unknown path. |
| 405 | `METHOD_NOT_ALLOWED` | Wrong method. |
| 500 | `INTERNAL_ERROR` | Unexpected exception. The exception text is not returned. |
| 502 | `PROVIDER_ERROR` | The provider returned an unusable response, or the answer was empty. |
| 503 | `LLM_NOT_CONFIGURED` | No API key. |
| 503 | `PROVIDER_UNAVAILABLE` | Network failure, HTTP 408, 425, 429, or any HTTP 5xx. |
| 504 | `PROVIDER_TIMEOUT` | The configured timeout elapsed. |

## Customer assistant

`POST /api/v1/assistant/turn` is a private, stateless RAG + tool-calling step called only by the Java wallet service with `X-Service-Token`. See [assistant design and learning notes](docs/assistant.md) for the architecture, contract and evals (`uv run payflow-ai-eval`, live model, spends quota).

## Configuration

| Variable | Default | Purpose |
| --- | --- | --- |
| `PAYFLOW_AI_ENVIRONMENT` | `local` | Enables docs for `local`, `test`, and `development`. |
| `PAYFLOW_AI_HOST` | `127.0.0.1` | Bind address. |
| `PAYFLOW_AI_PORT` | `8095` | Bind port. Chosen so it does not collide with the gateway on 8080 or the wallet service on 8087. |
| `PAYFLOW_AI_LOG_LEVEL` | `INFO` | Root log level. |
| `PAYFLOW_AI_LLM_BASE_URL` | `https://api.groq.com/openai/v1` | OpenAI-compatible origin. Credentials inside the URL are rejected. Production requires `https`. |
| `PAYFLOW_AI_LLM_MODEL` | `openai/gpt-oss-20b` | Model id sent to the provider. |
| `PAYFLOW_AI_LLM_API_KEY` | empty | Bearer token. `GROQ_API_KEY` is the fallback. |
| `PAYFLOW_AI_LLM_TIMEOUT_SECONDS` | `20` | Whole-request timeout, from just above 0 through 60. |
| `PAYFLOW_AI_LLM_MAX_OUTPUT_TOKENS` | `512` | `max_tokens` sent to the provider. Range 1–4096. |
| `PAYFLOW_AI_LLM_TEMPERATURE` | `0.2` | Sampling temperature. Range 0–2. |

Logs are single-line JSON on stdout. They include the correlation id, model, latency, and token counts. They do not include the question, the answer, the provider body, or the API key. `httpx` logging is held at warning so a debug session does not write the `Authorization` header.

The HTTP client ignores `HTTP_PROXY` and does not follow redirects. Both rules keep the bearer token from being replayed to a host that this configuration did not name.

## Security boundaries

- The service does not open a database connection and does not ship a database driver.
- It does not read or change wallet balances, payments, transfers, or ledger entries.
- It does not approve or reject transactions and does not implement Guardian rules.
- It does not authenticate customers. Until a Java façade exists, the only safe exposure is loopback or a private network.
- The chatbot prompt tells the model that it cannot see accounts. The service still cannot prove the model obeyed. Do not treat an answer as a financial record.
- Do not send real customer data, account numbers, or transaction payloads to Groq. The endpoint is for general product questions during local development.
- Browser clients must not call this service and must never receive the provider key.
- CORS is not enabled. That is intentional.

## Docker

The image is built for both ARM64 and AMD64 from `python:3.12-slim`. It runs as uid 10001 and listens on port 8095.

```sh
docker build --platform linux/arm64 -t payflow-ai:0.1.0 .
docker build --platform linux/amd64 -t payflow-ai:0.1.0 .
```

The container command is `payflow-ai`. Pass the API key at run time with `-e`. Do not bake it into the image. Do not add a public port mapping.

This milestone does not change `docker-compose.yml` or the Kubernetes manifests. Those files belong to the existing platform and are outside this service.

## Manual checks

These checks do not call Groq.

```sh
uv run payflow-ai
```

In another shell:

```sh
curl -sS -D - http://127.0.0.1:8095/api/v1/health
curl -sS -D - http://127.0.0.1:8095/api/v1/ready
curl -sS -D - http://127.0.0.1:8095/api/v1/chat \
  -H 'content-type: application/json' \
  -d '{"question":"What is a wallet?"}'
curl -sS -D - http://127.0.0.1:8095/api/v1/chat \
  -H 'content-type: application/json' \
  -d '{"question":"   "}'
```

Expected results without a key: health is HTTP 200, readiness is HTTP 503 with `credentials: missing`, the chat request is HTTP 503 `LLM_NOT_CONFIGURED`, and the blank question is HTTP 400 `INVALID_REQUEST`. Each response carries `X-Correlation-ID`.

A live Groq call spends quota. Do not run one until it is explicitly approved. After approval, set `PAYFLOW_AI_LLM_API_KEY` in `.env`, restart, and repeat the chat request. The answer must not invent a balance, a transaction id, or a payment status. Asking "what is my balance?" should produce a refusal to look up account data, not a number.

## Limitations

- One question in, one answer out. There is no conversation id, history, or streaming.
- Token counts are reported, not stored, and are not priced. Extra provider usage fields, including a separate reasoning-token count, are not itemized. A reported `total_tokens` is kept even when it is larger than input plus output.
- The model can ignore the system prompt and hallucinate. Nothing in this milestone checks the answer against PayFlow data, because this service is not allowed to read that data.
- There is no authentication, rate limit, or audit record between Java and Python.
- Provider failures are not retried. A retry can spend the token budget twice.
- The Docker image is not deployed.

## Next milestone

AI-02 should stay inside the same security boundary and add the next three product capabilities:

1. Server-sent streaming for the chat response, including client cancellation and the existing timeout.
2. A short conversation context owned by this service, still without a financial database.
3. Durable token-usage records so a later cost report has something to sum.

Agree the private Java façade contract before any browser work. The React readiness note already requires that the browser talk only to the gateway. Do not add retrieval, dispute tools, or MCP in AI-02.
