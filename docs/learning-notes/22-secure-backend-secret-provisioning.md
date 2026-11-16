# 22 — Milestone 5A: secure backend Secret provisioning

Executed 2026-11-16. Created only Kubernetes Secret payflow/backend-local (Opaque).
No backend Deployment created/applied/activated. No host Java service started.

## Source and private configuration inspection

Read the datasource blocks in the Merchant, Payment, Processor and Ledger
src/main/resources/application.yml files in memory. Compared username/password
values (including Merchant placeholder defaults) with the existing payflow-postgres
container environment captured through docker inspect. All four matched. No matching
saved PayFlow main-class IDE configurations were found in .idea XML; there is no
running host Java process supplying an effective override. Current Kubernetes
manifests bind all four datasources to the same two required Secret keys.

Read the ignored .env.keycloak.local privately and compared its existing
PAYFLOW_PAYMENT_SERVICE_SECRET in memory with the existing Keycloak container's
configuration. Nonempty and equal: PASS. No values, hashes, lengths, base64 strings
or complete environment/inspect dumps were displayed or saved.

Actual Payment configuration:

- MerchantAccessClient uses client ID payflow-payment-service,
  ClientAuthenticationMethod.CLIENT_SECRET_BASIC, client_credentials grant and
  merchant.access.resolve scope.
- Payment application.yml maps PAYFLOW_PAYMENT_SERVICE_SECRET into
  payflow.merchant-access.client-secret.
- Deployment PAYFLOW_TOKEN_URI is
  http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/token.
- The trusted issuer remains http://localhost:8180/realms/payflow. Host transport
  addresses do not change the issuer.

No token was requested and no Keycloak client was edited. Nonempty matching local
and container credentials do not prove a successful machine-token grant against
Keycloak's persisted client; that runtime check remains for activation verification.

## Database credential validation — actual results

For each database, ran a TCP psql connection from existing payflow-postgres through
host.docker.internal:5432, using libpq environment variables populated inside the
container from docker exec stdin. Username/password were never command arguments.
The SQL was exactly:

```sql
BEGIN READ ONLY;
SELECT 1;
COMMIT;
```

The fixed shell program read PGUSER, PGPASSWORD and PGDATABASE from stdin, exported
them, set PGHOST=host.docker.internal, PGPORT=5432 and PGCONNECT_TIMEOUT=5, then ran:

```sh
psql -X -At -v ON_ERROR_STOP=1 -c 'BEGIN READ ONLY; SELECT 1; COMMIT;'
```

Output/errors were captured privately; only pass/fail per database was displayed.
Each database was also tested with an intentionally incorrect generated password
through the same stdin path. Each attempt was rejected with password authentication
failure, confirming successful reads were not relying on passwordless trust.

| Database | Existing shared credential | Incorrect-password control |
| --- | --- | --- |
| payflow_merchant | PASS | Rejected |
| payflow_payment | PASS | Rejected |
| payflow_processor | PASS | Rejected |
| payflow_ledger | PASS | Rejected |

No application records, schema, topics or offsets were modified. Failed password
controls may leave ordinary authentication-failure audit logs, containing no password.
SELECT 1 confirms authentication/access, not complete table privileges, migrations
or application readiness.

## Exact Secret reference contract

Parsed all four actual Deployment YAML files using:

```sh
kubectl create --dry-run=client --validate=false -f <deployment.yaml> -o json
```

Assertions checked exact secretKeyRef names/keys, required (not optional) references,
and no additional environment Secret references. Four service assertion sets passed.

| Secret key | Container variable | Used by |
| --- | --- | --- |
| database-username | SPRING_DATASOURCE_USERNAME | Merchant, Payment, Processor, Ledger |
| database-password | SPRING_DATASOURCE_PASSWORD | Merchant, Payment, Processor, Ledger |
| payment-service-client-secret | PAYFLOW_PAYMENT_SERVICE_SECRET | Payment only |

The union is exactly these three keys. No manifest changed.

## Creation and key-only verification

Constructed a v1 Secret in process memory with metadata name backend-local,
namespace payflow, type Opaque and these three stringData entries populated from
the validated existing configuration. Reject blank or newline-bearing values.

Submitted with a subprocess argument array and credentials only on stdin:

```python
result = subprocess.run(
    ["kubectl", "--context", "docker-desktop", "create", "-f", "-"],
    input=json.dumps(secret_in_memory),
    text=True, capture_output=True, timeout=20,
)
```

No populated manifest, temporary credential file, shell variable assignment or
--from-literal argument was used. Captured command output was not printed; only a
fixed successful creation status was emitted. Used create rather than apply so an
existing Secret would not be overwritten and no last-applied annotation duplicates
credential contents. Secret storage follows cluster configuration; no encryption-at-rest
change is claimed.

Post-create verification requested only namespace/name/type and key names through a
kubectl Go template, never a Secret YAML/JSON dump or its data/base64 values:

```sh
kubectl --context docker-desktop -n payflow get secret backend-local \
  -o 'go-template={{.metadata.namespace}}/{{.metadata.name}} type={{.type}}{{"\n"}}{{range $key, $value := .data}}{{$key}}{{"\n"}}{{end}}'
```

Actual sanitized result:

```text
payflow/backend-local type=Opaque
database-password
database-username
payment-service-client-secret
```

Assertion checked that the returned key-name set exactly matched the required set.
No decoded value comparison was performed after creation, respecting the requested
post-create existence/key-only verification boundary.

## Preserved state and remaining activation gates

Final kubectl get deployments,pods shows only Gateway: 1/1, existing Pod
api-gateway-dc9b7b4c5-rc64c, historical restart count 1. No new application Pod or
Deployment. Final ps pid,comm inspection: zero executable /java processes.

Container identity/start-time assertions passed for application PostgreSQL, Kafka,
Keycloak PostgreSQL and Keycloak. Their existing IDs/start times are unchanged from
chapter 21. No Compose commands, restarts/recreations, credential rotations,
financial writes, HPA, Notification, commit or push occurred.

Flow now prepared: backend-local required references -> future Spring datasource
credentials and Payment machine-client credential. No running backend consumes this
Secret yet. Exact Never image usability and effective Merchant adapter checks remain
before approved activation. Gateway upstream is still the host Payment address.
No authenticated Gateway GET or new-payment test ran in this milestone.

Rollback: no rollback needed for successful provisioning. Do not remove the Secret
as routine cleanup: future Pods depend on it. Any later Secret removal/replacement
requires a reviewed action; never rotate existing DB/Keycloak credentials as an
incidental rollback. Stop for review before resuming activation.

## Files and validation

Created this chapter; updated README.md index and chapter 21 with the provisioning
resolution link. No Java, operational YAML or private configuration files changed.
Existing uncommitted work preserved. git diff --check passed. No commit/push.
