# 23 — Milestone 5B: controlled backend activation

Executed 2026-11-16. Activated Merchant -> Ledger -> Transaction Processor -> Payment,
then changed Gateway upstream to the Payment Kubernetes Service. All five are 1/1
Ready; current Pods have zero restarts. No new payment was created. Authenticated
human GET is prepared for private Postman login, not yet claimed as passed.

## Preflight actually verified

Docker/context and Kubernetes available, node desktop-control-plane Ready v1.36.1.
ps -axo pid,comm found zero executable /java processes. Existing namespace initially
contained only Gateway Pod/Deployment and Gateway/Kafka Services. Both PostgreSQL
containers healthy; Kafka, bridge, Keycloak running. Discovery succeeded from Gateway
Pod with canonical issuer http://localhost:8180/realms/payflow. Secret backend-local
existed with exactly database-username/database-password/payment-service-client-secret;
only key names were requested/displayed. Chapter 22 records prior credential validation.

All five exact :local image references visible through node crictl images. Before
EACH backend activation a separate temporary Pod used that service's exact image,
imagePullPolicy Never, copied nonroot/read-only security/resource configuration and
command `/bin/sh -c 'printf "IMAGE_NEVER_CHECK_PASS\n"; test -r /app/app.jar'`.
No env/Secret refs, probes or HTTP ports were supplied to diagnostic containers;
they could not start Java, connect to DBs or publish outboxes. Each Succeeded,
printed the marker, and was removed before activation. No remote pulls, alias changes,
rebuilds, image-policy changes or image-content changes were required. The prior
Python-image lookup problem did not reproduce for any of these application images.

Merchant source publisher review: SKIP LOCKED claim/lease implementation; still kept
one active instance, with host Merchant absent. Image inspection found no adapter,
profile, Spring config/JSON or JVM environment overrides, and standard java -jar
/app/app.jar entrypoint. Deployment supplies no secret adapter override/local mounts;
source default unavailable applies, startup profile default. This supports existing
merchant authorization; local webhook secret provisioning remains unavailable.
No Notification was deployed. Merchant's own TCP connection to kafka:29092 succeeded
with bounded curl telnet (no protocol payload); KafkaAdmin startup completed without
ERROR and bootstrap.servers was kafka:29092. Empty Merchant outbox is not publication
proof; no test event was created to force such proof.

## Applied resources and order

First applied ONLY these seven reviewed resources with replicas 0:

- Deployment/merchant-service and Service/merchant-service (8086).
- Deployment/ledger-service and Service/ledger-service (8083).
- Deployment/transaction-processor, no Service or HTTP probes/port.
- Deployment/payment-service and Service/payment-service (8081).

Parsed and asserted zero replicas before application. After applying, asserted all
four desired replicas 0 and only Gateway Pod existed. No backend started at staging.
Then used exact image preflight above before each scale to 1, in listed dependency
order. Merchant provides synchronous authorization; Ledger becomes ready before
Processor can emit results; Payment opens request handling last.

Actual command forms:

```sh
kubectl --context docker-desktop apply -f infra/kubernetes/merchant-service/deployment.yaml -f infra/kubernetes/merchant-service/service.yaml -f infra/kubernetes/ledger-service/deployment.yaml -f infra/kubernetes/ledger-service/service.yaml -f infra/kubernetes/transaction-processor/deployment.yaml -f infra/kubernetes/payment-service/deployment.yaml -f infra/kubernetes/payment-service/service.yaml
kubectl --context docker-desktop create -f <temporary-command-overridden-image-check.json>
kubectl --context docker-desktop -n payflow wait --for=jsonpath='{.status.phase}'=Succeeded pod/<image-check> --timeout=25s
kubectl --context docker-desktop -n payflow logs <image-check>
kubectl --context docker-desktop -n payflow delete pod <image-check> --wait=true --timeout=30s
kubectl --context docker-desktop -n payflow scale deployment/<service> --replicas=1
kubectl --context docker-desktop -n payflow rollout status deployment/<service> --timeout=180s
```

Commands repeated sequentially Merchant -> Ledger -> Processor -> Payment, never
moving forward until service-specific checks passed. Host Java absence was rechecked
before subsequent image preflights. No overlapping outbox publisher was started.

## Startup, DB and Kafka evidence

| Service | Actual startup | DB/Liquibase | Kafka/application readiness |
| --- | --- | --- | --- |
| Merchant | Started in 19.733s | Hikari connection; no changesets, previously 5 | Service health 200; own Kafka TCP success; protected GET 401 |
| Ledger | Started in 15.597s | Hikari connection; no pending changes | ledger-service-group assigned payment-processed partitions 0,1,2; health 200; protected GET 401 |
| Processor | Started in 14.656s | Hikari connection; no pending changes | transaction-processor-group assigned payment-events partitions 0,1,2; no HTTP server |
| Payment | Started in 17.483s | Hikari connection; no pending changes | payment-service-group assigned payment-processed partitions 0,1,2; health 200; protected GET 401 |

Actual selected logs (timestamps UTC, abbreviated logger prefixes):

```text
13:19:48.549 Merchant HikariPool-1 - Added connection org.postgresql.jdbc.PgConnection
13:19:53.507 Merchant Database is up to date, no changesets to execute
13:20:01.446 Started MerchantServiceApplication in 19.733 seconds
13:20:53.198 Ledger HikariPool-1 - Added connection org.postgresql.jdbc.PgConnection
13:20:56.191 Ledger Database is up to date, no changesets to execute
13:21:03.301 ledger-service-group: partitions assigned: [payment-processed-0, payment-processed-1, payment-processed-2]
13:21:30.994 Processor Database is up to date, no changesets to execute
13:21:37.843 Started TransactionProcessorApplication in 14.656 seconds
13:21:39.578 transaction-processor-group: partitions assigned: [payment-events-0, payment-events-1, payment-events-2]
13:22:07.761 Payment Database is up to date, no changesets to execute
13:22:15.604 Started PaymentServiceApplication in 17.483 seconds
13:22:17.206 payment-service-group: partitions assigned: [payment-processed-0, payment-processed-1, payment-processed-2]
```

Current startup logs for all five services were captured privately and checked for
ERROR lines: none. Payment has an existing open-in-view default warning; no unrelated
JPA/source change made. HTTP startup probe connection-refused periods before Tomcat
readiness are covered by startup grace. No runtime failure occurred. Processor rollout
returned Ready before Java startup completed; this was NOT treated as sufficient.
Explicit log polling required Started TransactionProcessorApplication plus actual
partition assignment before proceeding. No HTTP probes/Service were added.

## Actual Payment machine authorization check (no financial writes)

From Payment Pod, curl used PAYFLOW_PAYMENT_SERVICE_SECRET and PAYFLOW_TOKEN_URI
already injected into its environment; user/password passed through curl config
stdin, not command arguments or output. Captured token response in process memory;
validated expected issuer, azp payflow-payment-service, Merchant audience and scope.
No token or credential was displayed, persisted or exported.

Queried only the existing payflow-merchant-test identity ID with read-only SQL against
existing identity DB. Using the machine token, invoked Merchant resolver from Payment
Pod with issuer/subject via curl config stdin. Actual HTTP 200, existing membership
ACTIVE. MerchantAccessService.resolve is @Transactional(readOnly=true); this internal
POST resolves authorization, it does not create a payment. No roles/users/clients or
merchant state changed. This proves machine authorization and service transport; it
is not a human-token Payment GET through Gateway.

## Gateway cutover and source changes

After Payment health/auth checks, changed infra/kubernetes/api-gateway/deployment.yaml:

```yaml
- name: PAYFLOW_PAYMENT_SERVICE_URL
  value: "http://payment-service:8081"
```

Actual Service/payment-service port is 8081 with named targetPort http. Kept trusted
issuer localhost:8180 and reachable JWKS host.docker.internal:8180, audience
payflow-payment-api. Server dry run passed, applied Gateway Deployment, waited for
Recreate rollout; successful with fresh Pod and zero restarts. Brief Recreate downtime
is expected. Existing Gateway Service unchanged.

```sh
kubectl --context docker-desktop apply --dry-run=server -f infra/kubernetes/api-gateway/deployment.yaml
kubectl --context docker-desktop apply -f infra/kubernetes/api-gateway/deployment.yaml
kubectl --context docker-desktop -n payflow rollout status deployment/api-gateway --timeout=180s
```

Also updated four backend source Deployments from replicas 0 to 1 after successful
activation, and changed their staging comments to describe activation. Live scaling
was performed with kubectl scale; source now agrees with final desired state so a
later apply does not silently stop services. Recreate/Never and all other settings
unchanged. Applied-at-zero versions differ from final excerpts below only by this
replica field and comment. No operational Secret changes.

## Actual read-only routing/security checks

All HTTP checks used bounded curl from Gateway Pod unless stated:

| Check | Result |
| --- | --- |
| New Gateway /actuator/health | 200 |
| New Gateway -> http://payment-service:8081/actuator/health | 200 UP |
| Gateway existing payment GET without bearer | 401 |
| Gateway existing payment GET with deliberately invalid bearer | 401 |
| Gateway /actuator/env without bearer | 401 |
| Loopback localhost:18080/actuator/health | 200 UP |
| Payment machine grant from actual Pod | PASS expected claims |
| Payment Pod -> Merchant existing membership resolution | 200 ACTIVE |

401 proves Gateway rejection before forwarding, not authenticated route execution.
No human token was available/loaded for this milestone; authenticated GET is pending.

Read-only Kafka group inspection actually executed for each named group:

```sh
docker exec payflow-kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:29092 --describe --group <group>
```

All three groups had one member, all three partitions assigned, lag 0 across nine
rows. Processor payment-events offsets by partition 0/1/2: 7/2/5. Payment and Ledger
payment-processed offsets 0/1/2: 6/2/4 each. No consumer command, offset reset or topic
change was requested manually. Activated consumers may naturally commit offsets;
that normal application behavior is not a claim that offsets were frozen.

Read-only DB outbox summaries (BEGIN READ ONLY, SELECT state/status,count(*) GROUP BY,
COMMIT): Merchant empty, Payment PUBLISHED 12, Processor PUBLISHED 12; no pending
rows observed. Did not create events to exercise publishers. No new payment, balance
movement, journal posting request or idempotency replay was issued. No new E2E success
is claimed from old rows or zero lag.

## Authenticated GET prepared — human action still pending

Started a loopback-only forwarding session (active when this milestone finished):

```sh
kubectl --context docker-desktop -n payflow port-forward --address 127.0.0.1 service/api-gateway 18080:8080
```

In existing private Postman workspace, use the existing payflow-portal Authorization
Code + PKCE login; refresh/re-login normally if expired. Do not use a machine token
for the human Payment endpoint. Set only the local Gateway base URL to
http://localhost:18080 and send ONLY:

```http
GET http://localhost:18080/api/v1/payments/bd1ac6cb-f0c1-479e-a861-e72a0413c5ef
Authorization: Bearer <private Postman portal access token>
```

Expected (not observed here): 200 with same existing payment and SUCCESSFUL status.
Report status/payment ID/status only; never paste token/headers. Do not run collection,
POST payment or replay until separately approved. Port-forward chooses a Pod and is
not a scaling/load-balancing test. It may need restarting after Gateway rollout.

## Final state and preserved infrastructure

| Workload | Current Pod | Desired/Ready | Restarts |
| --- | --- | --- | --- |
| Gateway | api-gateway-cbf754474-65884 | 1/1 | 0 |
| Merchant | merchant-service-c8d796cf4-lqj7r | 1/1 | 0 |
| Ledger | ledger-service-846bb4d958-lxcxx | 1/1 | 0 |
| Processor | transaction-processor-5f9bf988c5-b6b4s | 1/1 | 0 |
| Payment | payment-service-c7ff68c68-jqt88 | 1/1 | 0 |

Read-only assertions confirm no host Java and unchanged container identity/start time:
application PostgreSQL e2bae529b2cf / 11:53:07.143156594Z;
Kafka 63bd41febbf5 / 11:53:07.141993844Z;
Keycloak 9d85be22cb43 / 13:00:07.808862384Z;
identity DB 40cdca77a409 / 12:59:52.194171919Z (all 2026-11-16).
No dependency restarted/recreated, no Compose commands, no Notification/HPA. Required
images used Never successfully. No commit/push. Original uncommitted work preserved.

## Request/event flow and rollback

Postman -> localhost port-forward -> Kubernetes Gateway -> Payment Service -> Payment
JWT validation -> Merchant Service membership lookup with Keycloak machine token.
Future explicitly approved payment creation -> existing Payment DB/outbox -> Kafka
payment-events -> Processor DB/outbox -> Kafka payment-processed -> Payment terminal
status and independent Ledger balanced journal. No global cross-service transaction.
No new payment has traversed this complete async flow during this milestone.

If rollback is required later: pause incoming writes, scale Payment then Processor to
zero and wait for actual Pod/JVM termination; do not force-delete, and verify node
termination if node health is uncertain. Scale Merchant/Ledger to zero too before
restoring their host counterparts. Recheck exact host run configuration before start;
never start overlapping publishers. Retain Secret, Services, DBs, topics and offsets.
Restore Gateway host URL only after host Payment/Merchant are verified healthy;
restore source and live Gateway configuration together. If fully stopping Kubernetes
backends, also change corresponding source replicas to zero to prevent a later apply
from unexpectedly restarting them. No rollback executed in this successful activation.

## Files changed and verification limits

Modified: four backend deployment.yaml files (replicas 1/comment), Gateway
deployment.yaml (Payment URL), learning-notes README index. Created: this chapter.
Three backend Services were applied unchanged. Processor Service remains absent.
Temporary image-check manifests/scripts lived only in /tmp; all diagnostic Pods
were deleted. No source/POM/Dockerfile/migration/credential changes. git diff --check
passed; no Java unit tests rerun for deployment-only changes. Live startup/HTTP/
authorization/group/outbox evidence above is the relevant verification.

## Complete final manifests for every applied resource

### infra/kubernetes/merchant-service/deployment.yaml

```yaml
# Activated as one replica after verified host-publisher shutdown and image preflight.
apiVersion: apps/v1
kind: Deployment
metadata:
  name: merchant-service
  namespace: payflow
  labels:
    app.kubernetes.io/name: merchant-service
    app.kubernetes.io/part-of: payflow
spec:
  replicas: 1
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

### infra/kubernetes/ledger-service/deployment.yaml

```yaml
# Activated as one replica after verified host-publisher shutdown and image preflight.
apiVersion: apps/v1
kind: Deployment
metadata:
  name: ledger-service
  namespace: payflow
  labels:
    app.kubernetes.io/name: ledger-service
    app.kubernetes.io/part-of: payflow
spec:
  replicas: 1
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

### infra/kubernetes/transaction-processor/deployment.yaml

```yaml
# Activated as one replica after verified host-publisher shutdown and image preflight.
apiVersion: apps/v1
kind: Deployment
metadata:
  name: transaction-processor
  namespace: payflow
  labels:
    app.kubernetes.io/name: transaction-processor
    app.kubernetes.io/part-of: payflow
spec:
  replicas: 1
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

### infra/kubernetes/payment-service/deployment.yaml

```yaml
# Activated as one replica after verified host-publisher shutdown and image preflight.
apiVersion: apps/v1
kind: Deployment
metadata:
  name: payment-service
  namespace: payflow
  labels:
    app.kubernetes.io/name: payment-service
    app.kubernetes.io/part-of: payflow
spec:
  replicas: 1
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

### infra/kubernetes/api-gateway/deployment.yaml

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: api-gateway
  namespace: payflow
  labels:
    app.kubernetes.io/name: api-gateway
    app.kubernetes.io/part-of: payflow
spec:
  replicas: 1
  strategy:
    type: Recreate
  selector:
    matchLabels:
      app.kubernetes.io/name: api-gateway
  template:
    metadata:
      labels:
        app.kubernetes.io/name: api-gateway
        app.kubernetes.io/part-of: payflow
    spec:
      automountServiceAccountToken: false
      terminationGracePeriodSeconds: 30
      securityContext:
        runAsNonRoot: true
        runAsUser: 10001
        runAsGroup: 10001
        fsGroup: 10001
        seccompProfile:
          type: RuntimeDefault
      containers:
        - name: api-gateway
          image: payflow-api-gateway:local
          imagePullPolicy: Never
          ports:
            - name: http
              containerPort: 8080
          env:
            - name: SERVER_ADDRESS
              value: "0.0.0.0"
            - name: GATEWAY_SERVER_PORT
              value: "8080"
            - name: PAYFLOW_PAYMENT_SERVICE_URL
              value: "http://payment-service:8081"
            - name: PAYFLOW_JWT_ISSUER
              value: "http://localhost:8180/realms/payflow"
            - name: PAYFLOW_JWT_JWK_SET_URI
              value: "http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/certs"
            - name: PAYFLOW_GATEWAY_JWT_AUDIENCE
              value: "payflow-payment-api"
            - name: JAVA_TOOL_OPTIONS
              value: "-XX:MaxRAMPercentage=65.0"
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
            failureThreshold: 30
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
