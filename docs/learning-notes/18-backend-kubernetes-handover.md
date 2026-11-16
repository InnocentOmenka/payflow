# 18 — Remaining backend manifests and safe handover (review only)

> Superseded review finding: Processor has no HTTP server. Its prepared HTTP/TCP
> probes and port 8082 Service must not be activated unchanged. See
> [post-restart review](19-post-restart-milestone-4-review.md) for source/JAR evidence,
> actual environment audit and corrected activation prerequisites. The earlier
> client-deserialization checks did not validate runtime suitability.


Prepared 2026-11-16. No workload applied, no host process stopped, no Secret created,
no infrastructure restarted. User reports the prior authenticated Gateway GET returned
SUCCESSFUL; this milestone did not repeat that request.

## Source findings and decisions

Payment and Processor `OutboxEventPublisher` use
`findTop100ByStatusOrderByCreatedAtAsc(PENDING)`, send to Kafka, then save PUBLISHED.
There is no row claim across instances. Producer idempotence does not prevent two
independent publishers from publishing the same outbox row. Both conditional beans
use `payflow.outbox.publisher.enabled`, default true. Keep one replica each and
Recreate updates. Recreate does not fence a host process or guarantee exclusivity
under force deletion/node failure: never force-delete a publisher Pod or start a
replacement until the old Java process is confirmed stopped.

Merchant has its own `MerchantOutboxPublisher`, enabled by default through
`payflow.merchant.outbox.enabled`, with SKIP LOCKED, claim tokens and leases.
Migrate it without overlap too. Its default secret adapter is `unavailable`;
merchant authorization works independently of webhook secret provisioning. Do not
assume a host local-files secret adapter is present in the image. Before activation,
inspect effective nonsecret host adapter/profile/path settings. If local-files is
active, stop for a reviewed mount/adapter plan; do not silently replace it with the
default. Webhook provisioning and Notification deployment are outside this milestone.

Spring Boot environment overrides map SPRING_DATASOURCE_URL to
spring.datasource.url and SPRING_KAFKA_BOOTSTRAP_SERVERS to
spring.kafka.bootstrap-servers, overriding the existing localhost YAML values.
No Java changes or new migrations are needed. Liquibase runs existing migrations
against each existing database on startup; inspect DATABASECHANGELOG and pending
changes before activation. Do not authorize unknown schema changes by starting a Pod.

Payment `MerchantAccessClient` uses payflow.merchant-access.base-url, token-uri and
client-secret. Without the secret it can start but authorization fails closed.
The required Secret reference prevents a missing Secret/key; it does not reject an empty value. Nonempty/value validity was checked separately before activation.
Preserve canonical issuer localhost:8180; only JWKS and token transport use the
host-reachable address. Keep existing Kafka groups and offsets unchanged.

## Important configuration

| Service | HTTP | Database | Kafka group | Additional setting |
| --- | --- | --- | --- | --- |
| Merchant | 8086 | payflow_merchant | producer only | PAYFLOW_MERCHANT_OUTBOX_ENABLED=true |
| Payment | 8081 | payflow_payment | payment-service-group | Merchant URL http://merchant-service:8086 |
| Processor | 8082 | payflow_processor | transaction-processor-group | PAYFLOW_OUTBOX_PUBLISHER_ENABLED=true |
| Ledger | 8083 | payflow_ledger | ledger-service-group | Existing result consumer and journal logic |

All four: replicas **0**, strategy Recreate, imported :local image with Never pull,
non-root UID/GID 10001, read-only root and writable bounded /tmp, no API token,
CPU request 250m/limit 1, memory request 384Mi/limit 768Mi. These are initial budgets,
not measured capacity. Startup gets 180 seconds for Spring/Liquibase; readiness
uses public /actuator/health; liveness uses TCP so a database outage alone does not
cause restarts. Health does not prove authorization, consumer lag or outbox progress.
Shutdown grace is 90 seconds with a 20-second Spring phase timeout; inspect shutdown
completion rather than assuming the grace period proves no process remains.

Secret `backend-local` must contain database-username, database-password and
payment-service-client-secret. Populate from existing private values after review,
without changing Keycloak clients or printing values. No populated Secret YAML is
tracked. Verify the username/password apply to all four databases; if they differ,
use service-specific Secrets before proceeding. Kubernetes Secrets are encoded,
not inherently encrypted at rest. Credentials must never enter learning notes/logs.

## Handover runbook — commands below are planned, not executed

1. Restore read-only visibility of docker-desktop and Docker. Confirm namespace,
   existing bridge, five imported images, dependency container IDs/start times,
   Pod-to-host DB/Keycloak reachability and Kafka advertised reconnect. Do not
   restart/recreate Kafka, PostgreSQL or Keycloak. Kafka active logDir /tmp/kafka-logs
   is not safely on the expected volume.
2. Review these manifests. Verify actual image build/source correspondence, host
   configurations, credentials, adapters, Liquibase state, resources and current
   process identities. Old recorded PIDs are not safe kill targets. Capture the
   exact IDE run configurations/private env needed to restore each host service.
3. After approval, provision the required Secret privately and server-dry-run all
   eight manifests. Apply at zero replicas, verify zero backend Pods. Do not use
   recursive apply over infra/kubernetes. Zero replicas are deliberately retained
   in source: later reapplying these files will scale running workloads down.
4. Pause payment creation/load generators. Keep Gateway on its existing host
   upstream. Capture read-only baseline payment/processor outbox counts, Kafka
   group lag and Ledger journal counts; allow current work to drain. Never delete
   outboxes, reset offsets or require empty queues when a dependency is unhealthy.
5. Stop host Payment gracefully through its verified IDE configuration/process.
   Confirm that exact process has exited and port 8081 has no host listener.
   This creates a planned write outage and ensures no new accepted payments.
   Stop host Processor gracefully, confirm exact process exit and port 8082 closed.
   Stop host Ledger and Merchant similarly (8083 and 8086). Do not stop infrastructure
   or unrelated host services. Port closure alone is insufficient proof: inspect
   process identity/exit as well. Resolve any uncertain exit before starting Pods.
6. Start Merchant, Ledger, Processor, then Payment, one at a time. For each:

   ```sh
   kubectl --context docker-desktop -n payflow scale deployment/merchant-service --replicas=1
   kubectl --context docker-desktop -n payflow rollout status deployment/merchant-service --timeout=240s
   ```

   Substitute ledger-service, transaction-processor, then payment-service. Inspect
   logs/events/health and verify only one active publisher per service. Existing
   pending records and Kafka offsets continue; do not change groups or replay data
   manually. Inspect progress and failures before reopening payment traffic.
7. From Gateway Pod check Payment Service DNS/health. Switch upstream only after
   Payment and its Merchant resolver are ready:

   ```sh
   kubectl --context docker-desktop -n payflow set env deployment/api-gateway PAYFLOW_PAYMENT_SERVICE_URL=http://payment-service:8081
   kubectl --context docker-desktop -n payflow rollout status deployment/api-gateway --timeout=180s
   ```

   At this approved stage update the Gateway source deployment to the same URL so
   future applies cannot silently restore the host upstream. Recreate restarts its
   Pod; restart any stale localhost:18080 port-forward. Repeat authenticated existing
   payment GET using private Postman PKCE credentials. Never export bearer tokens.
8. In the next reviewed E2E milestone create one fresh payment with a new idempotency
   key using the actual DTO contract. Record accepted payment ID, terminal GET,
   Payment/Processor outbox publication, Kafka processing/receipts and one balanced
   Ledger journal for that ID. Reusing an existing SUCCESSFUL payment proves read
   routing only. Do not claim the async lifecycle passed until these agree.

## Rollback

Pause new traffic. Scale Kubernetes Payment and Processor to zero, and confirm their
actual Java processes/Pods have terminated before restarting either host publisher.
If Merchant/Ledger return to host too, stop their Pods first. Restore original verified
host run configurations and private credentials, then restore Gateway host URL and
source manifest together. Preserve DBs/outboxes/offsets; inspect ambiguous in-flight
publication using existing receipt/idempotency behavior. Never delete namespace,
force-delete Pods, reset offsets or recreate dependency containers. Pending events
are expected to retry; delivery remains at least once.

## Execution flow after approved cutover

Client -> Gateway -> Payment Service DNS -> Payment JWT validation -> Merchant
resolver via machine token from existing Keycloak -> Payment database + outbox ->
Kafka payment-events -> Processor database + result outbox -> Kafka payment-processed
-> independent Payment terminal-status consumer and Ledger balanced-journal consumer.
There is no cross-service database transaction. No Notification service is deployed.

## Validation evidence and limits

Local kubectl client deserialization and structural assertions are recorded below.
Live Kubernetes access failed: 127.0.0.1:64225 connection refused even outside the
sandbox; Docker socket /Users/mac/.docker/run/docker.sock was absent. No Java process
identity could be confirmed. These observations do not prove infrastructure was
stopped on the user's desktop. Server validation, image checks, readiness, credentials,
Liquibase state, host shutdown, E2E, HPA and k6 remain unverified/unexecuted.
No Java tests were run: this milestone changes manifests/docs only. No commit/push.

## Complete reviewed manifest contents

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

## Checks actually executed for this preparation

Each of the eight files was passed to:

```sh
kubectl create --dry-run=client --validate=false -f <manifest> -o json
```

Result: **8/8 deserialized successfully**, without API writes. A Python assertion
pass checked all four zero-replica/Recreate deployments, Deployment/Pod/Service
selector consistency, exact imported image names/Never policy, matching HTTP ports,
Kafka bootstrap and database host overrides, required DB Secret references and
Payment machine-secret reference. **4/4 service assertion sets passed.**
`git diff --check` passed. `--validate=false` avoids unavailable server schema;
these checks are not server-side schema/admission validation or runtime tests.

Files created: the deployment.yaml and service.yaml pair under each of
infra/kubernetes/{merchant-service,payment-service,transaction-processor,ledger-service},
and this chapter. Modified: docs/learning-notes/README.md to link this chapter.
Existing uncommitted files were preserved. Gateway source still points to host
Payment, deliberately pending the reviewed cutover. No Secret values were read.

Milestone 4 preparation is ready for review. Deployment is a subsequent approved
step after live visibility and preflight checks are restored; HPA/k6 remains later.
