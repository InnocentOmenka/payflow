# 21 — Controlled backend activation: stopped at missing Secret

> Resolved in [Milestone 5A](22-secure-backend-secret-provisioning.md): the existing
> shared database credential passed all four read-only TCP checks, and backend-local
> was created securely. No application workload was activated. The blocker below
> records the historical Milestone 5 attempt.


Executed 2026-11-16. Milestone 5 requested Merchant -> Ledger -> Processor -> Payment,
then Gateway cutover and authenticated GET. New-payment creation requires separate
explicit approval. This attempt stopped at the first activation blocker.

## Actual preflight results

| Check | Evidence/result |
| --- | --- |
| Host publishers | ps -axo pid,comm: zero executable /java processes |
| Host application listeners | lsof: no 8080/8081/8082/8083/8086 listener |
| Kubernetes node | desktop-control-plane Ready, v1.36.1 |
| Existing workload | api-gateway 1/1; only Gateway Pod present |
| Existing Services | api-gateway and ExternalName kafka only |
| Application PostgreSQL | e2bae529b2cf running, healthy; StartedAt 2026-11-16T11:53:07.143156594Z |
| Kafka | 63bd41febbf5 running; StartedAt 2026-11-16T11:53:07.141993844Z |
| Bridge | 40b7a5685824 running; StartedAt 2026-11-16T13:00:17.935034375Z |
| Identity PostgreSQL | 40cdca77a409 running, healthy; StartedAt 2026-11-16T12:59:52.194171919Z |
| Keycloak | 9d85be22cb43 running; StartedAt 2026-11-16T13:00:07.808862384Z |
| Required backend-local Secret | API returned NotFound |

Kafka, bridge and Keycloak do not have Docker health checks configured. Their
running status alone is not a fresh protocol-health test. The previous milestone
verified Kafka metadata/JWKS, but those protocol checks were not repeated here.
All dependency IDs/start times match the preceding recovery observations.
No overlapping host/Kubernetes Merchant, Payment or Processor publishers exist in
this snapshot. Recheck immediately before later activation.

## Exact commands/checks performed

```sh
ps -axo pid,comm
kubectl --context docker-desktop get nodes
kubectl --context docker-desktop -n payflow get deployments,pods,services
lsof -nP -iTCP -sTCP:LISTEN
```

Python captured `docker inspect <dependency>` for the five named containers in memory
and printed only ID prefix, status, health and StartedAt. It captured
`kubectl --context docker-desktop -n payflow get secret backend-local -o json`
in memory. The API returned NotFound, printed as a status only. No Secret values
were displayed. Source inspection read the four deployment manifests,
Merchant SecretProviderConfiguration and Payment application.yml.

## Blocking Secret contract

All four Deployments require Secret backend-local in namespace payflow:

| Secret key | Container environment variable | Actual Spring binding |
| --- | --- | --- |
| database-username | SPRING_DATASOURCE_USERNAME | spring.datasource.username |
| database-password | SPRING_DATASOURCE_PASSWORD | spring.datasource.password |
| payment-service-client-secret | PAYFLOW_PAYMENT_SERVICE_SECRET (Payment only) | payflow.merchant-access.client-secret through application.yml |

Required secretKeyRef prevents missing keys, not blank values. Verify nonempty
values and validity for every target database before activation. Payment's value
must be the existing payflow-payment-service client secret, not a newly generated
one. Do not edit Keycloak clients or rotate credentials to satisfy this gate.

## Secure provisioning procedure — planned, NOT executed

After approval to provision this missing Secret:

1. Read the existing application PostgreSQL container's database username/password
   privately in memory. Confirm these credentials actually authenticate to all four
   existing databases (payflow_merchant, payflow_payment, payflow_processor,
   payflow_ledger) over TCP with read-only SELECTs. Container environment is a
   candidate credential source, not proof the live roles still use that password.
   If credentials differ by database, revise references to per-service Secrets first.
2. Read PAYFLOW_PAYMENT_SERVICE_SECRET from the existing ignored .env.keycloak.local
   privately. Compare it in memory with the existing Keycloak container setting;
   neither source alone proves the persisted client uses it. Verify against the
   persisted client configuration/read-only inspection, or a separately approved
   machine-token check that prints only pass/fail and never token/body/headers.
3. Construct a v1 Secret object in memory with type Opaque, metadata name backend-local
   and namespace payflow, and the three stringData keys above. Feed JSON directly to
   kubectl stdin using a subprocess argument array:

   ```python
   # Planned pattern only; credentials is a privately validated in-memory mapping.
   secret = {
       "apiVersion": "v1", "kind": "Secret", "type": "Opaque",
       "metadata": {"name": "backend-local", "namespace": "payflow"},
       "stringData": credentials,
   }
   result = subprocess.run(
       ["kubectl", "--context", "docker-desktop", "create", "-f", "-"],
       input=json.dumps(secret), text=True, capture_output=True,
   )
   # Print only a fixed success/failure status after checking returncode.
   # Never print secret, input, raw stdout/stderr or an exception containing input.
   ```

   Use create so a concurrent existing Secret is not overwritten. Do not put values
   in --from-literal arguments, shell history, repository YAML, terminal output,
   tracked files or learning notes. Avoid kubectl apply's last-applied annotation
   duplicating the credentials. Kubernetes Secrets are not inherently encrypted at rest.
4. Fetch the resulting Secret through captured subprocess output; compare decoded
   key values in memory and emit booleans only. No populated Secret export is needed.

No provisioning command or credential validation above was executed in this attempt.
The explicit user instruction says stop when a Secret is missing; the general
activation authorization does not override that stop gate.

## Remaining gates and planned execution flow

Merchant source defaults payflow.secrets.adapter to unavailable. Its manifest supplies
no override or local-files mounts; expected configuration is unavailable. No running
Merchant exists, so effective runtime configuration cannot yet be verified. Before
activation inspect exact image configuration/application resources for overrides;
confirm authorization-only operation is intended, preserving any required webhook
adapter rather than silently abandoning it.

The four exact :local references under imagePullPolicy Never remain untested for fresh
startup in this attempt. Prior cache visibility is not sufficient, especially given
the earlier diagnostic Never lookup failure. After the Secret blocker is resolved,
verify each exact application reference using a command-overridden diagnostic that
cannot execute Java/publish events; do not change pull policy or rebuild silently.
No such diagnostic Pod was started here.

After all gates pass, reviewed seven manifests are applied at zero replicas; verify
zero backend Pods before scaling anything. Activate one at a time:

- Merchant: synchronous Payment authorization dependency.
- Ledger: make the result consumer ready before processing can produce new results.
- Processor: verify startup, DB connection and Kafka assignment without HTTP probes.
- Payment: verify authorization dependency and request/result handling last.

Keep Merchant/Payment/Processor host JVMs absent and all Kubernetes services at one
replica. Pending outboxes may progress on activation; do not manually replay records,
change groups, alter offsets or create topics. Only after Payment readiness switch
Gateway live configuration and source URL together to http://payment-service:8081.
Then perform authenticated GET using private existing portal authentication.

Planned request/event flow:
Client -> Gateway -> Payment -> Merchant resolver with existing machine credentials;
accepted payment + outbox -> Kafka payment-events -> Processor + result outbox ->
Kafka payment-processed -> independent Payment result update and Ledger balanced journal.
No create request or other financial write was sent in this attempt. Test preparation,
new-payment approval and post-test read-only evidence collection remain pending.

## Rollback and final status

No runtime change occurred, so no rollback action is required now. In a later partial
activation, pause traffic, scale each affected publisher to zero and confirm the
actual JVM/Pod terminated before restoring its host counterpart. Do not force-delete
or start overlapping publishers. Restore Gateway host upstream only if verified host
Payment and Merchant are healthy. Preserve existing DBs/outboxes/Kafka topics and
offsets. Full planned cutover/rollback details remain in chapters 18–20.

Applied resources: **none**. Operational YAML changes: **none**. Application startup
logs/tests, fresh Never image checks, authenticated GET and payment E2E: **not run**.
No Java services or diagnostic Pods started; no dependency restarted/recreated.
No HPA/Notification/commit/push. Existing uncommitted work preserved.

Files changed this attempt: this chapter and README.md index only.
`git diff --check` passed. Stop for review/provisioning of backend-local before
resuming activation.
