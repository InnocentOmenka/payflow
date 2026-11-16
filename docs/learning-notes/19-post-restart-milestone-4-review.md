# Post-restart audit and Milestone 4 review — 2026-11-16

> Subsequent recovery: [chapter 20](20-safe-infrastructure-recovery.md) records
> working Docker/Kubernetes access, restored existing identity containers and bridge,
> and the corrected Processor deployment/deleted Service. The eight YAML excerpts
> below preserve the earlier review snapshot and are not current activation files.


Review only. No apply/scale, process start/stop, container restart/recreation, Secret
creation, database write, offset reset, commit or push was performed.

## Actual read-only environment findings

| Check | Actual result |
| --- | --- |
| Docker CLI/context | /usr/local/bin/docker, desktop-linux |
| Docker Desktop backend | No Docker Desktop/backend process matched ps pid,comm; only com.docker.vmnetd PID 318 matched |
| Docker socket | /var/run/docker.sock symlinks to /Users/mac/.docker/run/docker.sock; target absent |
| Docker daemon/containers | docker info and docker ps -a fail: socket absent; same result through IDE terminal |
| kubectl context | docker-desktop |
| Node and namespace | API 127.0.0.1:64225 refused connection; readiness/existence unverified |
| PostgreSQL/Kafka/Keycloak | Current container presence/status/data not observable; NOT assumed lost or stopped |
| Bridge and live Service/kafka | Not observable; cannot assert bridge missing |
| Gateway deployment/health | Not observable; prior Ready status is historical only |
| Imported five images | Not observable in node containerd; local JARs are not evidence of imported images |
| Host Java | ps -axo pid,comm returned zero executable /java processes |
| Host listeners | No listeners matched 5432,8180,9092,29092,8080,8081,8082,8083,8086,18080 |

No stale pre-restart PID may be used. No host service stop is currently needed based
on this snapshot, but repeat process inspection immediately before activation.
Do not start Docker Desktop automatically: its existing container restart policies
may start infrastructure, outside this read-only audit. Restore environment visibility
under an explicitly agreed recovery step; never recreate dependency containers.

When Docker becomes reachable, first inspect existing containers, mounts, IDs and
start times. If dependencies are stopped, report that state rather than starting them.
If only the bridge is absent and the existing Kafka container/network are healthy,
the safe additive action for later approval is:

```sh
sh infra/kubernetes/kafka-networking/start-bridge.sh
```

The helper uses --rm, so disappearance after reboot is plausible, not verified. The
script creates only a socat helper on payflow_default mapping 127.0.0.1:29092 to
kafka:29092; it does not change Kafka. If a helper exists, inspect rather than replace
it. Verify bridge reachability using the existing kafka-readiness.py protocol checks.
The source Service/kafka is ExternalName host.docker.internal, port 29092; live
presence and DNS must be checked separately. Preserve Kafka /tmp/kafka-logs.

## Manifest verdict — not ready to activate unchanged

All four Deployments have replicas: 0 and Recreate. All eight YAML files client-
deserialized successfully using kubectl create --dry-run=client --validate=false.
This is not schema/admission validation. API-server dry runs were skipped because
the cluster is unavailable. Complete actual YAML is reproduced below without edits.

**Processor defect:** its POM has Kafka/JPA/Liquibase/Actuator but no web starter.
The built local executable JAR was also inspected: no Tomcat, Jetty, Undertow,
Spring MVC/WebFlux or Reactor Netty libraries. Actuator alone does not open HTTP.
Thus the prepared startup/readiness HTTP probes and TCP liveness at 8082 fail.
The prior preparation incorrectly treated this worker as an HTTP application.
Before activation remove Processor HTTP probes, container port, SERVER_ADDRESS,
SERVER_PORT and SERVER_SHUTDOWN; omit its Service from application. No application
Service is required for an outbound Kafka consumer/producer. Retain the eighth file
here for this requested review; it should be removed in the approved correction.
Do not add a web starter merely to justify the Service. With no application readiness
probe, Kubernetes Running/Ready only proves container execution, so separately
require startup logs, consumer assignment/lag, DB connectivity and outbox progress.
The imported image remains unverified; inspect image identity before relying on
local JAR evidence for runtime behavior. HTTP port closure cannot prove worker exit.

## Environment variable verification against actual code

| Manifest variable | Actual binding/source | Verdict |
| --- | --- | --- |
| SERVER_ADDRESS | Boot server.address | Valid for Merchant/Payment/Ledger; inert on nonweb Processor |
| SERVER_PORT | Boot server.port; each application.yml server.port | 8086/8081/8083 valid; 8082 cannot create worker HTTP server |
| SERVER_SHUTDOWN | Boot server.shutdown | graceful for HTTP apps; inert on worker |
| SPRING_DATASOURCE_URL | application.yml spring.datasource.url | Overrides localhost to host.docker.internal:5432 |
| SPRING_DATASOURCE_USERNAME | application.yml spring.datasource.username | backend-local/database-username required |
| SPRING_DATASOURCE_PASSWORD | application.yml spring.datasource.password | backend-local/database-password required |
| SPRING_KAFKA_BOOTSTRAP_SERVERS | application.yml spring.kafka.bootstrap-servers | kafka:29092; requires bridge AND live ExternalName |
| SPRING_JPA_SHOW_SQL | Boot spring.jpa.show-sql | false; overrides existing show-sql where present |
| SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE | Boot spring.lifecycle.timeout-per-shutdown-phase | 20s per phase, not a total shutdown guarantee |
| JAVA_TOOL_OPTIONS | Java 21 JVM environment handling, not a Spring property | MaxRAMPercentage=65.0 |
| PAYFLOW_JWT_ISSUER | application.yml placeholder -> ResourceServerJwtConfiguration | http://localhost:8180/realms/payflow; Merchant/Payment/Ledger only |
| PAYFLOW_JWT_JWK_SET_URI | application.yml placeholder -> ResourceServerJwtConfiguration | http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/certs |
| PAYFLOW_MERCHANT_BASE_URL | Payment application.yml -> MerchantAccessClient base-url | http://merchant-service:8086 |
| PAYFLOW_TOKEN_URI | Payment application.yml -> MerchantAccessClient token-uri | http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/token |
| PAYFLOW_PAYMENT_SERVICE_SECRET | Payment application.yml -> MerchantAccessClient client-secret | backend-local/payment-service-client-secret required |
| PAYFLOW_OUTBOX_PUBLISHER_ENABLED | Payment/Processor @ConditionalOnProperty payflow.outbox.publisher.enabled | true; exactly one active publisher each |
| PAYFLOW_MERCHANT_OUTBOX_ENABLED | MerchantOutboxPublisher @ConditionalOnProperty payflow.merchant.outbox.enabled | true; preserve single-instance handover |

Merchant MERCHANT_DATABASE_* and KAFKA_BOOTSTRAP_SERVERS placeholders do not prevent
higher-priority direct SPRING_DATASOURCE_* / SPRING_KAFKA_BOOTSTRAP_SERVERS overrides.
JPA ddl-auto stays validate; existing Liquibase migrations still execute on startup.
Verify pending migrations before activating; no new migration is proposed.

| Service | Existing database | Topics | Existing consumer group | JWT audience |
| --- | --- | --- | --- | --- |
| Merchant | payflow_merchant | produces merchant-webhook-config (default configurable) | none | payflow-merchant-api |
| Payment | payflow_payment | produces payment-events; consumes payment-processed | payment-service-group | payflow-payment-api |
| Processor | payflow_processor | consumes payment-events; produces payment-processed | transaction-processor-group | none |
| Ledger | payflow_ledger | consumes payment-processed; failure topic payment-processed-ledger-dlt | ledger-service-group | payflow-ledger-api |

Topics/groups were checked in application.yml, KafkaTopicConfig and @KafkaListener.
Do not reset offsets or rename groups. Existing error-handler/DLT configuration stays
unchanged. Merchant default topic may be overridden on host: runtime is not available.

## Secret and effective-adapter verification

Read the ignored .env.keycloak.local in memory and printed only existence/nonempty
booleans: file exists, PAYFLOW_PAYMENT_SERVICE_SECRET is nonempty. No value, length,
hash, token or private process arguments were printed. This proves local availability,
not that it still matches Keycloak. No matching saved PayFlow main-class run configs
were found by the .idea XML inspection. No running Payment process exists to inspect.

MerchantAccessClient uses client ID payflow-payment-service, CLIENT_SECRET_BASIC,
client_credentials grant, merchant.access.resolve scope. The YAML reference chain is
correct. Cluster Secret presence/keys/value equality and live Keycloak authentication
remain blocked. When the cluster returns, inspect only Secret key names and compare
values privately in memory; never print kubectl Secret YAML. A token grant check, if
later authorized, should emit only success/failure and expected claim checks.
A required Secret key prevents a missing key, but does NOT reject an empty value.
Explicitly check nonempty values before activation.

Merchant has no running process, so there is no current effective runtime adapter.
SecretProviderConfiguration defaults to unavailable; these manifests supply no
adapter override, no dev profile and no secret filesystem mounts. Thus their intended
configuration uses unavailable (assuming verified image has no extra override).
The previous host adapter is not recoverable from this audit. local-files requires
dev plus directory/master-key files; do not silently abandon an existing adapter.
Confirm the intended authorization-only configuration or review required mounts before
activation. Notification and webhook feature changes remain out of scope.

## Safe activation sequence — future, requires review and working environment

1. Re-audit live Docker/container IDs, node Ready, namespace, Gateway health, bridge,
   Service/kafka, dependency reachability and the five exact imported images. On the
   existing node container use read-only `docker exec desktop-control-plane crictl images`
   (confirm its actual name first) or existing containerd tooling. Docker images alone
   do not prove Kubernetes image cache presence. Never start a diagnostic Pod during
   this review. Verify DB migrations and required Secret values privately.
2. Correct Processor manifest as described, review it, and server-dry-run each retained
   manifest with `kubectl --context docker-desktop apply --dry-run=server -f <file>`.
   Expect validation success, zero desired replicas, no persisted objects. Apply at
   zero replicas only after approval. Pause POST traffic/load generators; inspect
   existing outboxes and Kafka group lag read-only, allow accepted work to drain.
3. Immediately enumerate host Java identities safely (filter args in memory, print
   only PID and recognized PayFlow main class). If restarted services exist, stop
   host Payment first to prevent new accepted work, then host Processor, then Ledger
   and Merchant. Use their verified IDE run sessions or SIGTERM to the freshly
   identified exact process, never stale PIDs or killall. Confirm actual process exit,
   including child JVMs. No running host JVMs were found in this audit; recheck anyway.

| Kubernetes activation order | Host process that must be absent first | Verification |
| --- | --- | --- |
| merchant-service | com.innocodes.payflow.merchant.MerchantServiceApplication | No matching JVM; no host 8086 listener |
| ledger-service | com.innocodes.payflow.ledger.LedgerServiceApplication | No matching JVM; no host 8083 listener |
| transaction-processor | com.innocodes.payflow.processor.TransactionProcessorApplication | No matching JVM; do NOT rely on port 8082 |
| payment-service | com.innocodes.payflow.payment.PaymentServiceApplication | No matching JVM; no host 8081 listener |

Before each activation use `ps -axo pid,comm` and a private main-class inspection;
`lsof -nP -iTCP:<HTTP-port> -sTCP:LISTEN` is an additional HTTP check, not worker proof.
Never print full JVM arguments/environment because credentials may be embedded.

4. Scale one at a time, only with the corresponding host JVM confirmed absent:

```sh
kubectl --context docker-desktop -n payflow scale deployment/merchant-service --replicas=1
kubectl --context docker-desktop -n payflow rollout status deployment/merchant-service --timeout=240s
kubectl --context docker-desktop -n payflow scale deployment/ledger-service --replicas=1
kubectl --context docker-desktop -n payflow rollout status deployment/ledger-service --timeout=240s
kubectl --context docker-desktop -n payflow scale deployment/transaction-processor --replicas=1
kubectl --context docker-desktop -n payflow rollout status deployment/transaction-processor --timeout=240s
kubectl --context docker-desktop -n payflow scale deployment/payment-service --replicas=1
kubectl --context docker-desktop -n payflow rollout status deployment/payment-service --timeout=240s
```

After each, inspect Pods/events/startup logs (redact secrets before sharing). Expected:
one Pod, no crash loop, successful existing DB connection/migration validation;
HTTP apps healthy, worker Kafka assignment and existing group lag progressing.
Do not infer Processor application readiness from rollout success alone. At most
one Payment publisher and one Processor publisher across all environments.

5. Verify Payment Service DNS/health and Merchant resolution. Only then update Gateway
   live upstream and source together to http://payment-service:8081 in the approved
   cutover. Restart stale port-forward and verify authenticated GET of existing payment.
   A later approved new-payment E2E must correlate payment ID, terminal result,
   outboxes/receipts and one balanced Ledger journal. No HPA/Notification now.

## Rollback actions

Pause traffic; scale migrated publisher deployments to zero. Verify every affected
Pod/Java process has actually terminated before restoring any corresponding host
publisher. Example planned commands:

```sh
kubectl --context docker-desktop -n payflow scale deployment/payment-service --replicas=0
kubectl --context docker-desktop -n payflow wait --for=delete pod -l app.kubernetes.io/name=payment-service --timeout=180s
kubectl --context docker-desktop -n payflow scale deployment/transaction-processor --replicas=0
kubectl --context docker-desktop -n payflow wait --for=delete pod -l app.kubernetes.io/name=transaction-processor --timeout=180s
```

Do not force-delete or bypass a shutdown timeout. If node health is uncertain, Pod
absence alone is insufficient fencing; verify process termination on the node.
Stop Merchant/Ledger Pods too before restoring their hosts. Restore saved private
host configuration only after termination proof; restore Gateway host upstream only
when host Payment/Merchant are healthy. If hosts were already stopped and no verified
run configs exist, leave traffic paused and resolve configuration instead of guessing.
Preserve all DB records, outboxes, Kafka topics, offsets, issuer and Keycloak clients.
Recreate does not fence host processes; no exactly-once publication guarantee exists.

## All eight actual manifest files (unchanged during this review)

### infra/kubernetes/merchant-service/deployment.yaml

```yaml
# Staged at zero: review and verify host exit before scaling to one.
apiVersion: apps/v1
kind: Deployment
metadata:
  name: merchant-service
  namespace: payflow
  labels:
    app.kubernetes.io/name: merchant-service
    app.kubernetes.io/part-of: payflow
spec:
  replicas: 0
  strategy:
    type: Recreate
  selector:
    matchLabels:
      app.kubernetes.io/name: merchant-service
  template:
    metadata:
      labels:
        app.kubernetes.io/name: merchant-service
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
        - name: merchant-service
          image: payflow-merchant-service:local
          imagePullPolicy: Never
          ports:
            - name: http
              containerPort: 8086
          env:
            - name: SERVER_ADDRESS
              value: "0.0.0.0"
            - name: SERVER_PORT
              value: "8086"
            - name: SPRING_DATASOURCE_URL
              value: "jdbc:postgresql://host.docker.internal:5432/payflow_merchant"
            - name: SPRING_KAFKA_BOOTSTRAP_SERVERS
              value: "kafka:29092"
            - name: SPRING_JPA_SHOW_SQL
              value: "false"
            - name: SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE
              value: "20s"
            - name: SERVER_SHUTDOWN
              value: "graceful"
            - name: JAVA_TOOL_OPTIONS
              value: "-XX:MaxRAMPercentage=65.0"
            - name: PAYFLOW_JWT_ISSUER
              value: "http://localhost:8180/realms/payflow"
            - name: PAYFLOW_JWT_JWK_SET_URI
              value: "http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/certs"
            - name: PAYFLOW_MERCHANT_OUTBOX_ENABLED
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
          startupProbe:
            httpGet:
              path: /actuator/health
              port: http
            periodSeconds: 2
            timeoutSeconds: 2
            failureThreshold: 90
          readinessProbe:
            httpGet:
              path: /actuator/health
              port: http
            periodSeconds: 5
            timeoutSeconds: 2
            failureThreshold: 3
          livenessProbe:
            tcpSocket:
              port: http
            periodSeconds: 10
            timeoutSeconds: 2
            failureThreshold: 3
          volumeMounts:
            - name: tmp
              mountPath: /tmp
      volumes:
        - name: tmp
          emptyDir:
            sizeLimit: 64Mi
```

### infra/kubernetes/merchant-service/service.yaml

```yaml
apiVersion: v1
kind: Service
metadata:
  name: merchant-service
  namespace: payflow
  labels:
    app.kubernetes.io/name: merchant-service
    app.kubernetes.io/part-of: payflow
spec:
  type: ClusterIP
  selector:
    app.kubernetes.io/name: merchant-service
  ports:
    - name: http
      port: 8086
      targetPort: http
      protocol: TCP
```

### infra/kubernetes/payment-service/deployment.yaml

```yaml
# Staged at zero: review and verify host exit before scaling to one.
apiVersion: apps/v1
kind: Deployment
metadata:
  name: payment-service
  namespace: payflow
  labels:
    app.kubernetes.io/name: payment-service
    app.kubernetes.io/part-of: payflow
spec:
  replicas: 0
  strategy:
    type: Recreate
  selector:
    matchLabels:
      app.kubernetes.io/name: payment-service
  template:
    metadata:
      labels:
        app.kubernetes.io/name: payment-service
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
        - name: payment-service
          image: payflow-payment-service:local
          imagePullPolicy: Never
          ports:
            - name: http
              containerPort: 8081
          env:
            - name: SERVER_ADDRESS
              value: "0.0.0.0"
            - name: SERVER_PORT
              value: "8081"
            - name: SPRING_DATASOURCE_URL
              value: "jdbc:postgresql://host.docker.internal:5432/payflow_payment"
            - name: SPRING_KAFKA_BOOTSTRAP_SERVERS
              value: "kafka:29092"
            - name: SPRING_JPA_SHOW_SQL
              value: "false"
            - name: SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE
              value: "20s"
            - name: SERVER_SHUTDOWN
              value: "graceful"
            - name: JAVA_TOOL_OPTIONS
              value: "-XX:MaxRAMPercentage=65.0"
            - name: PAYFLOW_JWT_ISSUER
              value: "http://localhost:8180/realms/payflow"
            - name: PAYFLOW_JWT_JWK_SET_URI
              value: "http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/certs"
            - name: PAYFLOW_MERCHANT_BASE_URL
              value: "http://merchant-service:8086"
            - name: PAYFLOW_TOKEN_URI
              value: "http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/token"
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
            - name: PAYFLOW_PAYMENT_SERVICE_SECRET
              valueFrom:
                secretKeyRef:
                  name: backend-local
                  key: payment-service-client-secret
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
          startupProbe:
            httpGet:
              path: /actuator/health
              port: http
            periodSeconds: 2
            timeoutSeconds: 2
            failureThreshold: 90
          readinessProbe:
            httpGet:
              path: /actuator/health
              port: http
            periodSeconds: 5
            timeoutSeconds: 2
            failureThreshold: 3
          livenessProbe:
            tcpSocket:
              port: http
            periodSeconds: 10
            timeoutSeconds: 2
            failureThreshold: 3
          volumeMounts:
            - name: tmp
              mountPath: /tmp
      volumes:
        - name: tmp
          emptyDir:
            sizeLimit: 64Mi
```

### infra/kubernetes/payment-service/service.yaml

```yaml
apiVersion: v1
kind: Service
metadata:
  name: payment-service
  namespace: payflow
  labels:
    app.kubernetes.io/name: payment-service
    app.kubernetes.io/part-of: payflow
spec:
  type: ClusterIP
  selector:
    app.kubernetes.io/name: payment-service
  ports:
    - name: http
      port: 8081
      targetPort: http
      protocol: TCP
```

### infra/kubernetes/transaction-processor/deployment.yaml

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
          ports:
            - name: http
              containerPort: 8082
          env:
            - name: SERVER_ADDRESS
              value: "0.0.0.0"
            - name: SERVER_PORT
              value: "8082"
            - name: SPRING_DATASOURCE_URL
              value: "jdbc:postgresql://host.docker.internal:5432/payflow_processor"
            - name: SPRING_KAFKA_BOOTSTRAP_SERVERS
              value: "kafka:29092"
            - name: SPRING_JPA_SHOW_SQL
              value: "false"
            - name: SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE
              value: "20s"
            - name: SERVER_SHUTDOWN
              value: "graceful"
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
          startupProbe:
            httpGet:
              path: /actuator/health
              port: http
            periodSeconds: 2
            timeoutSeconds: 2
            failureThreshold: 90
          readinessProbe:
            httpGet:
              path: /actuator/health
              port: http
            periodSeconds: 5
            timeoutSeconds: 2
            failureThreshold: 3
          livenessProbe:
            tcpSocket:
              port: http
            periodSeconds: 10
            timeoutSeconds: 2
            failureThreshold: 3
          volumeMounts:
            - name: tmp
              mountPath: /tmp
      volumes:
        - name: tmp
          emptyDir:
            sizeLimit: 64Mi
```

### infra/kubernetes/transaction-processor/service.yaml

```yaml
apiVersion: v1
kind: Service
metadata:
  name: transaction-processor
  namespace: payflow
  labels:
    app.kubernetes.io/name: transaction-processor
    app.kubernetes.io/part-of: payflow
spec:
  type: ClusterIP
  selector:
    app.kubernetes.io/name: transaction-processor
  ports:
    - name: http
      port: 8082
      targetPort: http
      protocol: TCP
```

### infra/kubernetes/ledger-service/deployment.yaml

```yaml
# Staged at zero: review and verify host exit before scaling to one.
apiVersion: apps/v1
kind: Deployment
metadata:
  name: ledger-service
  namespace: payflow
  labels:
    app.kubernetes.io/name: ledger-service
    app.kubernetes.io/part-of: payflow
spec:
  replicas: 0
  strategy:
    type: Recreate
  selector:
    matchLabels:
      app.kubernetes.io/name: ledger-service
  template:
    metadata:
      labels:
        app.kubernetes.io/name: ledger-service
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
        - name: ledger-service
          image: payflow-ledger-service:local
          imagePullPolicy: Never
          ports:
            - name: http
              containerPort: 8083
          env:
            - name: SERVER_ADDRESS
              value: "0.0.0.0"
            - name: SERVER_PORT
              value: "8083"
            - name: SPRING_DATASOURCE_URL
              value: "jdbc:postgresql://host.docker.internal:5432/payflow_ledger"
            - name: SPRING_KAFKA_BOOTSTRAP_SERVERS
              value: "kafka:29092"
            - name: SPRING_JPA_SHOW_SQL
              value: "false"
            - name: SPRING_LIFECYCLE_TIMEOUT_PER_SHUTDOWN_PHASE
              value: "20s"
            - name: SERVER_SHUTDOWN
              value: "graceful"
            - name: JAVA_TOOL_OPTIONS
              value: "-XX:MaxRAMPercentage=65.0"
            - name: PAYFLOW_JWT_ISSUER
              value: "http://localhost:8180/realms/payflow"
            - name: PAYFLOW_JWT_JWK_SET_URI
              value: "http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/certs"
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
          startupProbe:
            httpGet:
              path: /actuator/health
              port: http
            periodSeconds: 2
            timeoutSeconds: 2
            failureThreshold: 90
          readinessProbe:
            httpGet:
              path: /actuator/health
              port: http
            periodSeconds: 5
            timeoutSeconds: 2
            failureThreshold: 3
          livenessProbe:
            tcpSocket:
              port: http
            periodSeconds: 10
            timeoutSeconds: 2
            failureThreshold: 3
          volumeMounts:
            - name: tmp
              mountPath: /tmp
      volumes:
        - name: tmp
          emptyDir:
            sizeLimit: 64Mi
```

### infra/kubernetes/ledger-service/service.yaml

```yaml
apiVersion: v1
kind: Service
metadata:
  name: ledger-service
  namespace: payflow
  labels:
    app.kubernetes.io/name: ledger-service
    app.kubernetes.io/part-of: payflow
spec:
  type: ClusterIP
  selector:
    app.kubernetes.io/name: ledger-service
  ports:
    - name: http
      port: 8083
      targetPort: http
      protocol: TCP
```

## Files changed in this review

Created this chapter with the complete eight unchanged YAML manifests, source
verification and planned activation/rollback. Modified chapter 18 with a prominent
Processor correction notice and README.md with this review link. No operational
manifest changed. Existing uncommitted work remains intact; no commit or push.
`git diff --check` passed. Live API-server checks remain blocked.
