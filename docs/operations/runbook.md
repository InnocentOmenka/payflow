# Local runbook

How to build, run and check PayFlow on one machine. The local Kubernetes
deployment is described at the end.

## Build and verify

```sh
mvn -B -ntp verify
docker build -f services/wallet-service/Dockerfile -t payflow-wallet-service:review .
docker build -f services/api-gateway/Dockerfile -t payflow-api-gateway:review .
```

## Local dependencies

Copy `infra/config/local.env.example` to a private 0600 file outside tracked scope
(e.g. `.local-private/payflow.env`, directory0700). Generate strong local passwords;
never pass them as CLI arguments, paste tokens into history or commit the filled file.
The example intentionally has blank mandatory values.

```sh
docker compose --env-file .local-private/payflow.env config -q
docker compose --env-file .local-private/payflow.env up -d
```

The Compose project is `payflow-local` (PostgreSQL 5544, Redis 6380, Keycloak 8280).
Do not run `down -v`: it deletes the local data. Keycloak imports the realm `payflow`.
Customers register through the PKCE client `payflow-wallet-portal`; CUSTOMER is the
default role. Grant ADMIN/MERCHANT/SUPPORT only in the Keycloak admin console, never
through profile input. Direct password grant is disabled. Email (verification and
forgot-password) needs SMTP: `payflow-demo.py setup` loads it from the private
`.local-private/keycloak-smtp.env` (see `infra/keycloak/SMTP-SETUP.md`).

Start applications in separate terminals using the private-file launcher (it never
prints values and excludes identity-admin credentials from application environments):
```sh
python3 infra/scripts/run-local.py wallet --env-file .local-private/payflow.env
python3 infra/scripts/run-local.py gateway --env-file .local-private/payflow.env
```
The gateway listens on 8088 and forwards to the wallet on 8087;
`curl http://localhost:8088/actuator/health` checks it. The template points the
issuer/JWKS at Keycloak on 8280, the database at 5544 and Redis at 6380.
`WALLET_OUTBOX_ENABLED=false` keeps Kafka optional; create the wallet topic before
enabling publication.

## Verify critical journeys

Use a PKCE-obtained access token kept in a private client/session:
1. POST `/api/v1/customers` displayName/email; repeat to verify sameprofile.
2. GET `/api/v1/wallets`, then `/api/v1/wallets/{id}`; an unrelated token must be denied.
3. In an isolated fake dataset only, POST `/api/v1/fundings` with Idempotency-Key, then ADMIN
   `/api/v1/platform/admin/simulator/funding/{id}/success`; verify one credit and simulated=true.
4. Transfer to a second provisioned wallet; repeat exact key/payload; changed amount
   must conflict. Compare both balances and ADMIN reconciliation.
5. Reserve withdrawal, simulate failure; funds return once. No real bank payout occurs.

Full automated fixtures implement these flows without touching user databases.
Authenticated read-only k6: supply PAYFLOW_TOKEN_FILE, PAYFLOW_WALLET_ID and loopback
PAYFLOW_BASE_URL to `k6 run tests/performance/payflow-load.js` with PAYFLOW_MODE=read.
The script bounds VUs/duration; financial mode requires explicit ephemeral opt-in.
Do not aim it at Paystack or a real-money endpoint.

## Full local demo: everything together

Runs Keycloak, PostgreSQL and Redis (the Compose stack above), the
wallet service, the gateway, the Python AI service and the React app on one
machine, with the fake payment provider. No real money moves.

1. Private settings: `.local-private/payflow.env` (mode 0600) from the template
   above, plus `PAYFLOW_CORS_ORIGINS=http://localhost:5173`,
   `PAYFLOW_ASSISTANT_URL=http://127.0.0.1:8095` and a random
   `PAYFLOW_ASSISTANT_SERVICE_TOKEN` (at least 32 characters).
2. Start the Compose stack, then the wallet and gateway with `run-local.py`.
3. AI service (from `ai-service/`, Groq key in its private `.env`): export
   `PAYFLOW_AI_ASSISTANT_SERVICE_TOKEN` with the same token and
   `PAYFLOW_AI_ASSISTANT_ALLOW_EXTERNAL_PROVIDER=true` (test data only), then `uv run payflow-ai`.
4. Frontend (from `frontend/`), without editing `.env.local`; process variables win:
   `VITE_API_BASE_URL= VITE_DEV_API_PROXY_TARGET=http://localhost:8088
   VITE_KEYCLOAK_URL=http://localhost:8280 VITE_KEYCLOAK_REALM=payflow
   VITE_KEYCLOAK_CLIENT_ID=payflow-wallet-portal npx vite --port 5173 --strictPort`.
5. `python3 infra/scripts/payflow-demo.py setup` creates `demo-admin`,
   `demo-merchant` and `demo-customer` (`<name>@payflow.test`); random passwords
   are kept in `.local-private/payflow-demo-users.json`.
6. `python3 infra/scripts/payflow-demo.py smoke` runs the journey through the
   gateway: onboarding, admin merchant mapping, funding held by Guardian for
   REVIEW and approved, simulated settlement, merchant payment with idempotent
   replay, and four assistant questions answered with real tools and the LLM.

There is no admin UI. The platform accepts realm roles only from portal-client
tokens, so the script logs demo users in with Authorization Code + PKCE through
the Keycloak form (direct grant stays disabled). After a customer funds in the
browser, settle it with `payflow-demo.py settle-funding <handle>`. Map a merchant
with `payflow-demo.py map-merchant <handle> <CODE> "<name>"`.

Limits seen on 2026-12-16: the gateway allows 10 writes per minute per user (the
script waits on 429), and Groq's free tier for `openai/gpt-oss-20b` allows 100
model requests per day. An assistant question uses 1 to 3, and an eval run about 40.
When the provider refuses, the assistant answers 503 and the page says "unavailable".

Stop: end the Java, Python and Vite processes, then
`docker compose --env-file .local-private/payflow.env stop`.
Never use `down -v`: it deletes the demo volumes.

## Observability (optional)

Provision the isolated payflow-observability client secret privately; give it only
metrics.read and wallet audience. `infra/observability/refresh-token.py --help`
describes the private-file token refresh loop. Prometheus reads the short-lived token
from `.local-private/metrics-token`. Run the optional observability Compose file only
after Grafana credentials/token and the token-owner numeric UID/GID are supplied
(`id -u`, `id -g`; see the observability env template). No tokens appear in YAML. Collector
logs traces only; no persistent trace UI is claimed. Prometheus runs as the token-file owner and writes bounded ephemeral storage under
/tmp; do not make token files world readable. The refresh helper refuses broad
secret/directory permissions and replaces private token files atomically.

## Failure / rollback

Stop new wallet traffic before changing configuration. Restore the previous Gateway
image/route to disconnect platform endpoints. Scale only the new wallet to zero if
needed; retain DB volumes/journals/idempotency/outbox. Pending funding must be reconciled
by original reference, not recreated. Never delete Kafka topics/reset offsets or edit
ledger rows to fix a failure. Preserve evidence and use an authorized compensation.

## Local Kubernetes verification and recovery

The local cluster still uses the earlier namespace name `payflow2` for the wallet
(renaming it is part of the deployment milestone). Check it without changing data:

```sh
kubectl -n payflow get deploy api-gateway
kubectl -n payflow get hpa api-gateway
kubectl -n payflow2 get deploy,statefulset,pvc
kubectl -n payflow2 logs deployment/wallet-service --tail=100
python3 infra/scripts/verify-wallet-ledger.py
```

The last script reads the local wallet ledger and reports totals only. It requires
the existing local cluster and permissions; inspect its source before use. Use
`infra/scripts/provision-kubernetes.py` only for a fresh installation and never
replace an existing runtime Secret or PVC.

For test-mode Paystack provisioning use a mode-0600 private environment file and
`infra/scripts/create-paystack-secret.py`; the checked-in example contains no
credentials. Provide a test secret key, webhook signing secret, numeric integration
ID and an externally reachable HTTPS webhook endpoint. Enable Transfers only after
confirming test-account eligibility and OTP policy. Never put a secret in a command
argument, log, manifest, or Git. Treat provider timeouts as uncertain; reconcile the
original reference before any action, and never release its reservation based on a
timeout. Real-account integration remains unverified until these prerequisites exist.

Redis recovery quarantine is opt-in and fails closed after loss of its marker. It
requires one full hour from first observed recovery, covering the maximum Guardian
velocity window; restarting Redis can therefore temporarily block platform traffic.
Do not manually seed a readiness marker after a state loss or delete it to force
traffic through. Redis must be isolated and protected against eviction, selective
key deletion and unauthorized writes; this local single-node arrangement is not a
production Redis security or HA design. Existing pending financial intents still
require normal trusted reconciliation.

Build the wallet and gateway images from their Dockerfiles and import the exact
ARM64 tags into the node's containerd before applying the matching `infra/kubernetes`
manifests. A fresh installation also needs the realm, the wallet topic and private
credentials; the provisioning helper refuses to overwrite existing Secrets. Roll back
to the previous locally cached image and keep all database and Kafka state. Older
gateway/wallet images may lack the Redis recovery quarantine, so restoring them
weakens protection against lost counters.
