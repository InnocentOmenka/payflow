# 20 — Safe infrastructure recovery after Mac restart

Executed 2026-11-16. Docker/Kubernetes access was rechecked first and now works.
Earlier access failures describe a prior execution environment, not the current
Docker Desktop state. No application workload was applied or activated.

## Access and initial inspection

Commands actually executed (secret-bearing inspect output was parsed in memory,
never printed in full):

```sh
docker context show
docker info --format '{{.ServerVersion}}'
kubectl config current-context
kubectl --context docker-desktop get nodes
kubectl --context docker-desktop -n payflow get deployment api-gateway
docker ps -a --format '{{.Names}} {{.Status}}'
docker volume inspect payflow-identity_keycloak-postgres-data --format '{{.Name}} {{.Driver}} {{.Mountpoint}}'
docker network inspect payflow-identity_identity --format '{{.Name}} {{range .Containers}}{{.Name}} {{end}}'
docker network inspect payflow_default --format '{{.Name}} {{range .Containers}}{{.Name}} {{end}}'
```

Results: Docker context desktop-linux, engine 29.7.2; kubectl context docker-desktop;
node desktop-control-plane Ready, Kubernetes v1.36.1. Gateway 1/1 available.
Kafka, application PostgreSQL and Kafka UI already running; identity containers
exited; bridge absent from docker ps -a.

Inspected existing container State/Mounts/NetworkSettings/RestartPolicy/PortBindings
and an allowlist of nonsecret environment values. Logs were inspected with docker
logs --tail 50, filtered for shutdown/startup/import/error evidence. No password,
client secret, private token or complete environment dump was printed.

| Existing container | Identity prefix | Persistence/configuration | Initial state |
| --- | --- | --- | --- |
| payflow-identity-keycloak-db-1 | 40cdca77a409 | Named volume payflow-identity_keycloak-postgres-data at /var/lib/postgresql/data; DB/user keycloak | Exited 0, prior logs confirm clean shutdown |
| payflow-identity-keycloak-1 | 9d85be22cb43 | Read-only infra/keycloak/payflow-realm.json bind at /opt/keycloak/data/import/payflow-realm.json; durable identity is in PostgreSQL | Exited 137, OOMKilled false |

Both identity containers have restart policy no, explaining no automatic restart.
Both retain network payflow-identity_identity. Keycloak depends on keycloak-db
service_healthy in existing Compose labels. docker start does not enforce that
Compose dependency, so readiness was explicitly checked before starting Keycloak.
KC_DB=postgres, KC_DB_URL=jdbc:postgresql://keycloak-db:5432/keycloak,
KC_HOSTNAME=http://localhost:8180, strict hostname true, HTTP enabled true, loopback
8180->8080 binding. Existing command is start-dev --import-realm. The import bind
source exists. Existing database password was nonempty and matched KC_DB_PASSWORD
by an in-memory boolean comparison only. Exit 137 alone does not prove an OOM.
Historical deprecation/login-error log lines were not treated as startup failures.

## Existing identity containers recovered in order

Actually executed:

```sh
docker start payflow-identity-keycloak-db-1
docker exec payflow-identity-keycloak-db-1 pg_isready -U keycloak -d keycloak
```

A Python loop allowed up to 20 one-second retries; pg_isready succeeded. Before
starting Keycloak, executed via psql -X -v ON_ERROR_STOP=1 -U keycloak -d keycloak:

```sql
BEGIN READ ONLY;
SELECT name FROM realm WHERE name='payflow';
SELECT count(*) AS stored_payflow_users FROM user_entity
WHERE realm_id=(SELECT id FROM realm WHERE name='payflow');
SELECT client_id FROM client
WHERE realm_id=(SELECT id FROM realm WHERE name='payflow')
AND client_id IN ('payflow-portal','payflow-payment-service');
COMMIT;
```

Results: payflow realm present, 3 existing users, both named clients present.
This proves the existing volume contains identity records, not a complete backup
or exhaustive integrity audit. No realm/users/clients were created by our commands.

```sh
docker start payflow-identity-keycloak-1
```

Polled discovery with Python urllib (up to 30 attempts, 1-second interval) and
validated issuer then requested returned jwks_uri. Results:

- GET http://localhost:8180/realms/payflow/.well-known/openid-configuration: **200**.
- issuer exactly http://localhost:8180/realms/payflow.
- JWKS: **200**, 2 public keys.
- Fresh startup log: `Realm 'payflow' already exists. Import skipped`.
- Fresh startup log: Keycloak 26.8.2 started in 8.546s, listening on 8080.
- Identity DB subsequently healthy; Keycloak running.

The original containers, volume, realm and users were retained. The usual Keycloak
startup/session bookkeeping is not a claim of a byte-for-byte read-only startup.
No Compose command, realm import command, user edit or credential rotation ran.

## Kafka helper recovery and read-only Pod metadata check

Reviewed existing start-bridge.sh and kafka-service.yaml. Script refuses a wrong
Docker context or an existing helper, uses existing payflow_default, a digest-pinned
socat image, nonroot/read-only/drop-all configuration, --rm and loopback port 29092.
It forwards to existing kafka:29092 without changing Kafka listeners or storage.
Existing network contained Kafka/KafkaUI/application PostgreSQL. Broker protocol
health was checked, without producing/consuming, with:

```sh
docker exec payflow-kafka /opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server kafka:29092
kubectl --context docker-desktop -n payflow get service kafka -o yaml
sh infra/kubernetes/kafka-networking/start-bridge.sh
```

Broker responded as node 1, not fenced. Live Service/kafka already exists as
ExternalName host.docker.internal, port 29092; it was not applied or changed.
Bridge created as 40b7a5685824, running on payflow_default. Broker internal advertised
address remains kafka:29092, external remains localhost:9092. Active Kafka logDir
risk /tmp/kafka-logs remains; no broker restart/recreation/storage change occurred.

Used a temporary **diagnostic only** Pod payflow-recovery-metadata-check in namespace
payflow. It ran the exact existing kafka-readiness.py via python3 -B -c, with no
service-account token, nonroot 65532, read-only root, dropped capabilities and bounded
25m/32Mi requests, 250m/64Mi limits. No application images/services were started.
The diagnostic manifest is reproduced below; it was stored only under /tmp.

Initial Never policy failed with ErrImageNeverPull despite crictl listing the cached
Python image. Tried an added local alias and exact CRI image ID: lookup still failed.
Read-only kubelet logs confirmed the lookup failure; no kubelet/containerd restart
or configuration change was made. Deleted only our failed diagnostic Pod, retried
with the same pinned digest and IfNotPresent. Kubelet logged successful image pull
in 88ms; the Pod then Succeeded. Do not claim the final run used Never or that no
registry resolution occurred. The precise cause of the Never lookup failure remains
unresolved. It does not contradict cache presence, but requires attention before
activating backend manifests whose imagePullPolicy is Never; no app startup is
claimed from an image listing or a server dry run.

Actual diagnostic lifecycle commands:

```sh
kubectl --context docker-desktop create -f /tmp/payflow-recovery-metadata-pod.json
kubectl --context docker-desktop -n payflow wait --for=jsonpath='{.status.phase}'=Succeeded pod/payflow-recovery-metadata-check --timeout=45s
kubectl --context docker-desktop -n payflow logs payflow-recovery-metadata-check
kubectl --context docker-desktop -n payflow delete pod payflow-recovery-metadata-check --wait=true --timeout=30s
```

Image lookup diagnostics/temporary alias (alias later removed):

```sh
docker exec desktop-control-plane ctr -n k8s.io images ls
docker exec desktop-control-plane crictl inspecti docker.io/library/python@sha256:9ef1a599f863231c3d91e941389bfdc4a2d6070557243d54df1a4e57015b960e
docker exec desktop-control-plane ctr -n k8s.io images tag docker.io/library/python@sha256:9ef1a599f863231c3d91e941389bfdc4a2d6070557243d54df1a4e57015b960e docker.io/library/payflow-recovery-python:local
kubectl --context docker-desktop -n payflow set image pod/payflow-recovery-metadata-check metadata=payflow-recovery-python:local
kubectl --context docker-desktop -n payflow set image pod/payflow-recovery-metadata-check metadata=sha256:e75e9b18dfb7545737705492a76e260e4e23082807bc910c3f85f490c6122700
docker exec desktop-control-plane ctr -n k8s.io images rm docker.io/library/payflow-recovery-python:local
```

Results **4/4 PASS**:

| Check | Actual result |
| --- | --- |
| DNS kafka | 192.168.65.254 |
| DNS host.docker.internal | 192.168.65.254 |
| Kafka metadata bootstrap + advertised reconnect | broker node 1 at kafka:29092, reconnect PASS |
| Direct host bridge metadata | host.docker.internal:29092 PASS |

Both metadata responses show payment-events and payment-processed, each 3 partitions,
error code 0. Script uses Metadata v8 with allow_auto_topic_creation=false. No produce,
fetch, consumer join, topic creation or offset mutation was requested. Diagnostic
Pod and added image alias were removed; original cached images retained.

## Gateway and imported images

Actually executed curl from existing Gateway Pod with --max-time 5:

```sh
kubectl --context docker-desktop -n payflow exec deployment/api-gateway -- curl -sS --max-time 5 -o /dev/null -w 'JWKS HTTP=%{http_code}\n' http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/certs
kubectl --context docker-desktop -n payflow exec deployment/api-gateway -- curl -sS --max-time 5 -o /dev/null -w 'Payment HTTP=%{http_code}\n' http://host.docker.internal:8081/actuator/health
kubectl --context docker-desktop -n payflow exec deployment/api-gateway -- curl -sS --max-time 5 http://localhost:8080/actuator/health
docker exec desktop-control-plane crictl images
docker exec desktop-control-plane crictl images -o json
```

Results: JWKS **200**; Gateway **200 UP**; host Payment connection refused,
curl exit 7/HTTP 000. No host Java executable processes matched ps -axo pid,comm.
Host Payment was left stopped; that is separate from restored infrastructure.
Gateway remains 1/1 Running, existing Pod api-gateway-dc9b7b4c5-rc64c, historical
restart count 1 from before this task; we did not restart it.

| Imported :local application image | CRI image ID prefix |
| --- | --- |
| payflow-api-gateway | 0389d442500fb |
| payflow-merchant-service | 4af9a24c3e540 |
| payflow-payment-service | 359cd79cb13cf |
| payflow-transaction-processor | 0a74a22455d00 |
| payflow-ledger-service | cb083ea08538b |

All five are present in node containerd. This verifies cache metadata, not fresh
workload startup under Never (see diagnostic caveat above).

## Processor correction and validation

Modified infra/kubernetes/transaction-processor/deployment.yaml: removed all three
HTTP/TCP probes, unused containerPort 8082, SERVER_ADDRESS, SERVER_PORT and
SERVER_SHUTDOWN. Deleted infra/kubernetes/transaction-processor/service.yaml. Kept
replicas 0, Recreate, DB/Kafka/outbox settings, JVM/shutdown phase budget and container
security/resources. No Java/POM/image rebuild needed. The nonweb worker connects
outward to PostgreSQL and Kafka; no inbound Service is needed. Running/Ready without
a worker-specific readiness probe is not evidence of consumer readiness; check logs,
consumer assignment/lag and outbox progress in the later activation milestone.

Ran the following for each of four Deployments and the three remaining Services:

```sh
kubectl --context docker-desktop apply --dry-run=client -f <file> -o json
kubectl --context docker-desktop apply --dry-run=server -f <file> -o json
```

**7/7 client and 7/7 server dry runs passed.** Parsed outputs assert replicas 0 for
every Deployment, and absence of Processor ports/probes/SERVER_* env. Assertion also
confirms Processor Service file absent. No persisted apply occurred, and no backend
Deployment exists yet. git diff --check passed. No Java tests were necessary for
these manifest/doc changes; no E2E payment test was run.

## Final preservation evidence and boundaries

| Container | Same ID before/after | Unchanged StartedAt during task |
| --- | --- | --- |
| payflow-kafka | 63bd41febbf5 | 2026-11-16T11:53:07.141993844Z |
| payflow-postgres | e2bae529b2cf | 2026-11-16T11:53:07.143156594Z |

In-memory assertions compared full IDs and start times and passed. Identity container
IDs also remain 40cdca77a409 / 9d85be22cb43. Identity DB started at
12:59:52.194171919Z, Keycloak at 13:00:07.808862384Z, bridge at 13:00:17.935034375Z.
Final payflow resources: only Gateway Deployment/Pod and Gateway/Kafka Services.
No Payment/Processor/Merchant/Ledger/Notification Pods, no HPA, no host Java started.
No Compose up/down, database deletion, offset reset, commit or push.

Changed files this turn: Processor deployment.yaml; deleted Processor service.yaml;
this chapter; chapter 19 resolution notice; learning-notes README index. Existing
uncommitted work preserved. Recovery complete; stop for review before activation.

## Complete corrected Processor Deployment

```yaml
# Staged at zero: review and verify host exit before scaling to one.
apiVersion: apps/v1
kind: Deployment
metadata:
  name: transaction-processor
  namespace: payflow
  labels:
    app.kubernetes.io/name: transaction-processor
    app.kubernetes.io/part-of: payflow
spec:
  replicas: 0
  strategy:
    type: Recreate
  selector:
    matchLabels:
      app.kubernetes.io/name: transaction-processor
  template:
    metadata:
      labels:
        app.kubernetes.io/name: transaction-processor
        app.kubernetes.io/part-of: payflow
    spec:
      automountServiceAccountToken: false
      terminationGracePeriodSeconds: 90
      securityContext:
        runAsNonRoot: true
        runAsUser: 10001
        runAsGroup: 10001
        fsGroup: 10001
        seccompProfile:
          type: RuntimeDefault
      containers:
        - name: transaction-processor
          image: payflow-transaction-processor:local
          imagePullPolicy: Never
          env:
            - name: SPRING_DATASOURCE_URL
              value: "jdbc:postgresql://host.docker.internal:5432/payflow_processor"
            - name: SPRING_KAFKA_BOOTSTRAP_SERVERS
              value: "kafka:29092"
            - name: SPRING_JPA_SHOW_SQL
              value: "false"
            - name: SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE
              value: "20s"
            - name: JAVA_TOOL_OPTIONS
              value: "-XX:MaxRAMPercentage=65.0"
            - name: PAYFLOW_OUTBOX_PUBLISHER_ENABLED
              value: "true"
            - name: SPRING_DATASOURCE_USERNAME
              valueFrom:
                secretKeyRef:
                  name: backend-local
                  key: database-username
            - name: SPRING_DATASOURCE_PASSWORD
              valueFrom:
                secretKeyRef:
                  name: backend-local
                  key: database-password
          resources:
            requests:
              cpu: 250m
              memory: 384Mi
              ephemeral-storage: 64Mi
            limits:
              cpu: "1"
              memory: 768Mi
              ephemeral-storage: 128Mi
          securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities:
              drop: ["ALL"]
          volumeMounts:
            - name: tmp
              mountPath: /tmp
      volumes:
        - name: tmp
          emptyDir:
            sizeLimit: 64Mi
```

## Final diagnostic Pod (temporary, deleted)

```json
{
  "apiVersion": "v1",
  "kind": "Pod",
  "metadata": {
    "name": "payflow-recovery-metadata-check",
    "namespace": "payflow",
    "labels": {
      "app.kubernetes.io/part-of": "payflow-recovery-diagnostic"
    }
  },
  "spec": {
    "restartPolicy": "Never",
    "automountServiceAccountToken": false,
    "securityContext": {
      "runAsNonRoot": true,
      "runAsUser": 65532,
      "runAsGroup": 65532,
      "seccompProfile": {
        "type": "RuntimeDefault"
      }
    },
    "containers": [
      {
        "name": "metadata",
        "image": "docker.io/library/python@sha256:9ef1a599f863231c3d91e941389bfdc4a2d6070557243d54df1a4e57015b960e",
        "imagePullPolicy": "IfNotPresent",
        "command": [
          "python3",
          "-B",
          "-c",
          "\"\"\"Read-only Kafka Metadata v8 checks; no produce, consume or offset operations.\"\"\"\n\nimport json\nimport socket\nimport struct\nimport sys\n\nTIMEOUT = 3\nsocket.setdefaulttimeout(TIMEOUT)\n\ndef receive(sock, length):\n    value = b\"\"\n    while len(value) < length:\n        part = sock.recv(length - len(value))\n        if not part:\n            raise RuntimeError(\"Connection closed before complete protocol response\")\n        value += part\n    return value\n\nclass Reader:\n    def __init__(self, value):\n        self.value, self.pos = value, 0\n    def number(self, fmt):\n        size = struct.calcsize(fmt)\n        value = struct.unpack_from(fmt, self.value, self.pos)[0]\n        self.pos += size\n        return value\n    def i(self):\n        return self.number(\">i\")\n    def h(self):\n        return self.number(\">h\")\n    def string(self):\n        size = self.h()\n        if size == -1:\n            return None\n        if size < 0 or self.pos + size > len(self.value):\n            raise RuntimeError(\"Invalid Kafka string\")\n        value = self.value[self.pos:self.pos + size].decode()\n        self.pos += size\n        return value\n    def integers(self):\n        size = self.i()\n        if size < 0 or size > 1000:\n            raise RuntimeError(\"Invalid Kafka integer array\")\n        return [self.i() for _ in range(size)]\n\ndef kafka(host, port, follow=True):\n    client = b\"payflow-readonly-preparation\"\n    topics = [b\"payment-events\", b\"payment-processed\"]\n    body = struct.pack(\">i\", len(topics))\n    for topic in topics:\n        body += struct.pack(\">h\", len(topic)) + topic\n    body += b\"\\x00\\x00\\x00\"  # auto-create and authorization flags false\n    message = struct.pack(\">hhih\", 3, 8, 1001, len(client)) + client + body\n    with socket.create_connection((host, port), TIMEOUT) as conn:\n        conn.sendall(struct.pack(\">i\", len(message)) + message)\n        size = struct.unpack(\">i\", receive(conn, 4))[0]\n        if not 0 < size <= 2_000_000:\n            raise RuntimeError(\"Invalid Kafka response length\")\n        reader = Reader(receive(conn, size))\n    if reader.i() != 1001:\n        raise RuntimeError(\"Unexpected Kafka correlation ID\")\n    reader.i()  # throttle time\n    broker_count = reader.i()\n    if not 0 < broker_count <= 20:\n        raise RuntimeError(\"Invalid Kafka broker count\")\n    brokers = []\n    for _ in range(broker_count):\n        broker = {\"node_id\": reader.i(), \"host\": reader.string(), \"port\": reader.i()}\n        reader.string()  # rack\n        brokers.append(broker)\n    cluster, controller = reader.string(), reader.i()\n    topic_count = reader.i()\n    if not 0 <= topic_count <= 100:\n        raise RuntimeError(\"Invalid Kafka topic count\")\n    topic_details = []\n    for _ in range(topic_count):\n        error, name = reader.h(), reader.string()\n        reader.number(\">?\")  # is_internal\n        partitions = reader.i()\n        for _ in range(partitions):\n            reader.h(); reader.i(); reader.i(); reader.i()\n            reader.integers(); reader.integers(); reader.integers()\n        reader.i()  # topic authorized operations\n        topic_details.append({\"name\": name, \"error_code\": error, \"partitions\": partitions})\n    reader.i()  # cluster authorized operations\n    if any(t[\"error_code\"] != 0 for t in topic_details):\n        raise RuntimeError(\"Kafka metadata topic error: \" + str(topic_details))\n    detail = {\"bootstrap\": str(host) + \":\" + str(port), \"metadata_version\": 8,\n              \"brokers\": brokers, \"topics\": topic_details, \"controller\": controller}\n    if follow:\n        detail[\"advertised_endpoint_checks\"] = []\n        for broker in brokers:\n            try:\n                kafka(broker[\"host\"], broker[\"port\"], False)\n                detail[\"advertised_endpoint_checks\"].append({\"host\": broker[\"host\"], \"port\": broker[\"port\"], \"result\": \"PASS\"})\n            except Exception as exc:\n                detail[\"advertised_endpoint_checks\"].append({\"host\": broker[\"host\"], \"port\": broker[\"port\"], \"result\": \"FAIL\", \"error\": str(exc)})\n    return detail\n\ndef dns(host):\n    return sorted({item[4][0] for item in socket.getaddrinfo(host, None)})\n\n\ndef metadata_with_followup():\n    detail = kafka(\"kafka\", 29092)\n    if not all(b[\"host\"] == \"kafka\" and b[\"port\"] == 29092 for b in detail[\"brokers\"]):\n        raise RuntimeError(\"Unexpected advertised broker endpoint: \" + str(detail))\n    if not all(c[\"result\"] == \"PASS\" for c in detail[\"advertised_endpoint_checks\"]):\n        raise RuntimeError(\"Advertised broker follow-up failed: \" + str(detail))\n    return detail\n\n\ndef check(name, action):\n    try:\n        result = {\"test\": name, \"result\": \"PASS\", \"detail\": action()}\n    except Exception as error:\n        result = {\"test\": name, \"result\": \"FAIL\", \"error\": str(error)}\n    results.append(result)\n    print(json.dumps(result), flush=True)\n\n\nif __name__ == \"__main__\":\n    results = []\n    check(\"DNS kafka\", lambda: dns(\"kafka\"))\n    check(\"DNS host.docker.internal\", lambda: dns(\"host.docker.internal\"))\n    check(\"Kafka bootstrap metadata and advertised follow-up\", metadata_with_followup)\n    check(\"Direct host bridge metadata\", lambda: kafka(\"host.docker.internal\", 29092, False))\n    passed = sum(item[\"result\"] == \"PASS\" for item in results)\n    print(json.dumps({\"completed\": len(results), \"passed\": passed, \"failed\": len(results) - passed}))\n    sys.exit(0 if passed == len(results) else 1)\n"
        ],
        "securityContext": {
          "allowPrivilegeEscalation": false,
          "readOnlyRootFilesystem": true,
          "capabilities": {
            "drop": [
              "ALL"
            ]
          }
        },
        "resources": {
          "requests": {
            "cpu": "25m",
            "memory": "32Mi"
          },
          "limits": {
            "cpu": "250m",
            "memory": "64Mi"
          }
        }
      }
    ]
  }
}
```
