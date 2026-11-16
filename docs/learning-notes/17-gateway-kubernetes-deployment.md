# 17 — Gateway-only Kubernetes deployment

> Historical Gateway-only snapshot. The user subsequently confirmed the existing
> payment GET through localhost:18080 returned SUCCESSFUL; Codex did not independently
> capture that authenticated response. Chapter23 records the later Kubernetes
> Payment cutover; chapter24 records the new-payment SQL audit. The host-Payment
> YAML below is the original applied version, not the current upstream.


Executed **2026-11-16**, context docker-desktop, namespace payflow, source baseline b32244f plus existing uncommitted networking/docs work. This milestone creates only the Gateway Deployment and Service. No Payment/Merchant/Processor/Ledger/Notification workload, HPA, ConfigMap or Secret was created. Host applications and existing Docker dependencies remain untouched.

## Actual source inspected first

- [Gateway application.yml](../../services/api-gateway/src/main/resources/application.yml): port 8080, exact POST/GET Payment routes, upstream URL and JWT placeholders, 2s/3s bounded timeouts, redirects disabled.
- [GatewaySecurityConfiguration](../../services/api-gateway/src/main/java/com/innocodes/payflow/gateway/GatewaySecurityConfiguration.java): public GET /actuator/health, portal JWT/Payment audience/scopes/API roles for two routes, denyAll fallback, untrusted identity-header stripping.
- [KeycloakAccessTokens](../../shared/security-support/src/main/java/com/innocodes/payflow/security/KeycloakAccessTokens.java): separate reachable JWKS and trusted issuer, RS256/audience/time/type/shape validation.
- [GatewayUpstreamErrors](../../services/api-gateway/src/main/java/com/innocodes/payflow/gateway/GatewayUpstreamErrors.java): sanitized transport 502/timeout 504 before response commit.
- [Dockerfile](../../services/api-gateway/Dockerfile): Java 21 JRE, UID/GID 10001, read-only JAR, entrypoint java -jar /app/app.jar.

Existing imported image payflow-api-gateway:local is ARM64. The deployed CRI image ID was sha256:0389d442500fb88691c894312f7bafdf531f60e9c98e219e68d29f57303fe39f. imagePullPolicy Never ensures kubelet uses its existing node cache or fails rather than pulling a remote namesake.

## Verified addresses before and after deployment

Node read-only curl reached host Payment health at http://host.docker.internal:8081/actuator/health (200 UP) and Keycloak JWKS at http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/certs (200). The actual deployed Gateway Pod later repeated both checks with the same 200 results. No second Payment instance or proxy helper was needed.

Preserved canonical issuer: http://localhost:8180/realms/payflow. Expected audience: payflow-payment-api. Only JWKS transport uses the Pod-reachable host address. The same original user bearer will be forwarded to host Payment, which independently authenticates and performs Merchant membership/ownership checks. No token, client secret or password is present in these manifests.

## Complete Deployment — shown before application

Source: [infra/kubernetes/api-gateway/deployment.yaml](../../infra/kubernetes/api-gateway/deployment.yaml).

<!-- historical-excerpt: infra/kubernetes/api-gateway/deployment.yaml:1:93; upstream changed in chapter23 -->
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
              value: "http://host.docker.internal:8081"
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

## Complete Service — shown before application

Source: [infra/kubernetes/api-gateway/service.yaml](../../infra/kubernetes/api-gateway/service.yaml).

<!-- excerpt: infra/kubernetes/api-gateway/service.yaml:1:17 -->
```yaml
apiVersion: v1
kind: Service
metadata:
  name: api-gateway
  namespace: payflow
  labels:
    app.kubernetes.io/name: api-gateway
    app.kubernetes.io/part-of: payflow
spec:
  type: ClusterIP
  selector:
    app.kubernetes.io/name: api-gateway
  ports:
    - name: http
      port: 8080
      targetPort: http
      protocol: TCP
```

## Explain the Kubernetes configuration

| Field/object | PayFlow meaning |
| --- | --- |
| Deployment api-gateway | Controller keeps one desired Java process/Pod running |
| replicas 1 / Recreate | One instance; replacement avoids overlap but introduces update downtime |
| selector and matching Pod labels | Deployment owns the correct Pods; Service selects only Gateway |
| imagePullPolicy Never | Requires imported local image; no public registry pull/rebuild |
| inline env | Only seven nonsecret settings; separate ConfigMap/Secret not essential |
| SERVER_ADDRESS 0.0.0.0 | Tomcat accepts Pod-interface traffic rather than host-only loopback |
| PAYFLOW_PAYMENT_SERVICE_URL | Existing host Payment, not a Kubernetes Payment Deployment |
| issuer/JWKS/audience | Identity preserved, key retrieval reachable, existing capabilities unchanged |
| requests 250m/384Mi | Scheduler CPU/memory budget, not measured usage |
| limits CPU 1/memory 768Mi | Runtime cap; JVM heap max 65 percent leaves room for native/nonheap memory |
| ephemeral storage | Requests 64Mi/limit 128Mi, with tmp emptyDir bounded 64Mi |
| emptyDir /tmp | Temporary Pod-local Tomcat files; not persistent or application data storage |
| fsGroup/runAs 10001 | Allows non-root process access to temporary storage; image UID retained |
| readonly root + dropped ALL capabilities | Container cannot rewrite app.jar/root filesystem or gain privilege |
| no service-account token | Java Gateway needs no Kubernetes API credentials |
| ClusterIP Service | Stable cluster-only DNS/IP; no NodePort or public LoadBalancer |

The controller implicitly creates a ReplicaSet/Pod; the Service controller creates its Gateway EndpointSlice. Those are Gateway-related controller resources, not another service deployment. The pre-existing Kafka DNS alias remains unchanged.

## Health probes are intentionally different

Security permits only root GET /actuator/health. Live checks confirm /actuator/health/readiness and /liveness still return 401. Startup/readiness therefore use the public root path, not those protected group paths. Startup allows up to 30 attempts at 2 seconds each. Liveness checks TCP 8080 independently, avoiding restart loops when an external service is unavailable.

Root health proves the Gateway HTTP process is alive; it does not prove user authorization or Payment/Merchant availability. TCP liveness is deliberately basic and cannot detect every application deadlock. Successful outbound curl is connectivity evidence, not proof of authenticated proxy forwarding.

## Commands actually executed

Local YAML parsing/assertions checked one replica, correct Never image, probes and matching selectors. Then client/server validation and only these two resources were applied:

```sh
kubectl --context docker-desktop apply --dry-run=client -f infra/kubernetes/api-gateway/deployment.yaml -f infra/kubernetes/api-gateway/service.yaml
kubectl --context docker-desktop apply --dry-run=server -f infra/kubernetes/api-gateway/deployment.yaml -f infra/kubernetes/api-gateway/service.yaml
kubectl --context docker-desktop apply -f infra/kubernetes/api-gateway/deployment.yaml -f infra/kubernetes/api-gateway/service.yaml
kubectl --context docker-desktop -n payflow rollout status deployment/api-gateway --timeout=120s
kubectl --context docker-desktop -n payflow logs deployment/api-gateway --tail=65
kubectl --context docker-desktop -n payflow get pods,deployments,services
kubectl --context docker-desktop -n payflow get endpointslice -l kubernetes.io/service-name=api-gateway
```

Outputs: both dry runs passed; deployment.apps/api-gateway created; service/api-gateway created; deployment successfully rolled out.

Actual resources at verification:

```text
Pod api-gateway-dc9b7b4c5-rc64c: 1/1 Running, restarts0, IP10.244.0.7
Deployment/api-gateway: desired1, ready1, available1
Service/api-gateway: ClusterIP10.96.152.125, port8080/TCP
EndpointSlice/api-gateway-lt9hw: endpoint10.244.0.7:8080
```

IPs and Pod suffixes are observations, not deployment configuration; they can change on replacement.

## Startup and permissions evidence

```text
2026-11-16T10:39:14.915Z  INFO 1 --- [api-gateway] [           main] c.i.p.gateway.ApiGatewayApplication      : Starting ApiGatewayApplication v1.0.0-SNAPSHOT using Java 21.0.13 with PID 1 (/app/app.jar started by payflow in /app)
2026-11-16T10:39:39.486Z  INFO 1 --- [api-gateway] [           main] o.s.boot.tomcat.TomcatWebServer          : Tomcat started on port 8080 (http) with context path '/'
2026-11-16T10:39:39.535Z  INFO 1 --- [api-gateway] [           main] c.i.p.gateway.ApiGatewayApplication      : Started ApiGatewayApplication in 27.009 seconds (process running for 32.109)
uid=10001(payflow) gid=10001(payflow)
TMP writable=yes
JAR writable=no
```

A transient StartupProbe connection-refused event was recorded before Tomcat opened 8080. The configured startup grace covered initialization; the Pod became Ready with zero restarts. This is recorded, not hidden as 'no warnings'. No tuning or security change was needed.

## Service path and access

Executed from the Gateway container:

```sh
kubectl --context docker-desktop -n payflow exec deployment/api-gateway -- curl -sS --max-time 5 -w ' HTTP=%{http_code}\n' http://api-gateway.payflow.svc.cluster.local:8080/actuator/health
```

Response 200, status UP, verifies DNS/ClusterIP/endpoint routing from inside the cluster.

For host/Postman access, a new local forwarding session was started, leaving host Gateway 8080 untouched:

```sh
kubectl --context docker-desktop -n payflow port-forward --address 127.0.0.1 service/api-gateway 18080:8080
```

Output `Forwarding from 127.0.0.1:18080 -> 8080`. The session remains active for review; it is a local developer process, not a Kubernetes resource. A Service port-forward selects a Pod and is not a multi-replica load-balancing/HPA test. Stop only this new session when finished; do not stop host Java applications.

## Actual read-only HTTP results

All requests were GET through localhost:18080; no POST/payment creation occurred and no private token was loaded/logged.

| Request | Auth | Result |
| --- | --- | --- |
| /actuator/health | none | 200, status UP |
| /actuator/health/readiness | none | 401 |
| /actuator/health/liveness | none | 401 |
| /actuator/env | none | 401 |
| /internal/v1/merchant-access/resolve | none | 401; not an exposed route |
| /api/v1/payments/bd1ac6cb-f0c1-479e-a861-e72a0413c5ef | none | 401 |
| same Payment GET | deliberately invalid bearer | 401 |
| Pod to host Payment /actuator/health | none | 200 UP |
| Pod to Keycloak JWKS | none | 200 |
| Pod to Gateway Service DNS /actuator/health | none | 200 UP |

401 errors were sanitized 'Bearer authentication is required'. Denied requests do not prove forwarding: security rejects them before the proxy route. Existing automated Gateway routing tests cover forwarding with synthetic signed identities, but they were not rerun or substituted for live authenticated verification here.

## Authenticated read-only routing gate — pending

No usable human portal token is stored in the repository/private workspace. An existing Postman PKCE login is required, without exporting/pasting the token. The user was asked to perform:

```text
GET http://localhost:18080/api/v1/payments/bd1ac6cb-f0c1-479e-a861-e72a0413c5ef
Authorization: existing private payflow-portal OAuth access token in Postman
```

Expected, not yet observed: 200 with the same existing payment and SUCCESSFUL status. Until a response is confirmed, **authenticated Gateway-to-Payment forwarding in this deployed environment remains unverified**. Do not mint a fake token, change grants/roles, disable security or create a payment to make this check pass. User may report HTTP status/payment body only; never headers/token.

## Current request flow and preserved boundaries

Postman/local client -> loopback port-forward -> Gateway Service-selected Pod -> bearer validation with reachable JWKS and preserved issuer/audience -> exact GET/POST scope/role/client checks -> host Payment via host.docker.internal:8081 -> independent Payment authentication and existing Merchant resolver/ownership logic. No Payment write or asynchronous Kafka path was exercised in this milestone.

The original PostgreSQL/Kafka/Keycloak/KafkaUI container IDs/start times were inspected unchanged, as was the Kafka bridge. Host Merchant 7263, Payment 7462, Ledger 7468, Gateway 7470 and Processor 7465 remained present. Kafka data/listeners, DB records, identity configuration and host processes were not modified.

## Files and review boundary

Created only two operational manifests and this learning chapter; index/preparation/handoff/validation notes were updated. All actual YAML above was shown before applying. No Java source, Dockerfile/POM, migration, security configuration or unrelated resource changed. No commit/push.

Gateway deployment/startup/health/denial and connectivity checks pass. Authenticated read-only proxy verification remains the explicit user-login gate. Other services, real Kubernetes payment E2E, Metrics Server/k6/HPA and production hardening remain future work. Stop for review before adding any workload. Gateway-only rollback, if separately approved, is deletion of these two Gateway manifests; never delete the namespace or dependency/network resources.
