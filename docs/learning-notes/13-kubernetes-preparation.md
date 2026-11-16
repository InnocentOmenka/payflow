# 13 — Kubernetes concepts and safe local deployment preparation

## What is complete versus planned

**Current result (2026-11-16):** five imported Java 21 images have passed exact imagePullPolicy Never preflights and now run as five 1/1 Ready Kubernetes Deployments. Kafka INTERNAL networking uses the additive bridge and ExternalName Service/kafka, verified metadata/reconnect 4/4. The four existing databases are reachable/authenticated; each application connected with no pending migrations. Secret backend-local was provisioned privately, Keycloak issuer was preserved, and Payment's machine-token/Merchant resolver path passed. Gateway routes to Kubernetes Payment. One approved NGN 10 payment is SQL-audited SUCCESSFUL with one balanced journal and zero consumer lag. See [recovery](20-safe-infrastructure-recovery.md), [activation](23-controlled-backend-activation.md) and [payment audit](24-single-payment-e2e-verification.md).

**Still deferred:** Metrics Server/k6/HPA, Notification runtime and production hardening. Payment/Processor remain single-publisher; Kafka storage risk remains unresolved. The 357-test build count below is historical evidence from containerization, not a fresh test run. The conceptual preparation material below records the original decisions, with current configuration identified explicitly.

## Docker, Kubernetes, and cloud platforms

Docker builds images and manages containers. Kubernetes reconciles desired workload state across nodes: an API/control plane schedules Pods, controllers replace failed instances, node runtimes execute containers, and Services give stable network identity. Kubernetes is not a Java framework, image builder, payment consistency mechanism, or cloud provider. A Mac can host a local cluster because Docker Desktop provides Linux virtualization; the node/container workload runs there, not as Linux processes directly on the macOS kernel. See [Kubernetes architecture](https://kubernetes.io/docs/concepts/architecture/) and [Docker Desktop settings](https://docs.docker.com/desktop/settings-and-maintenance/settings/).

EKS and GKE offer managed Kubernetes in AWS/Google Cloud. The providers operate control-plane infrastructure; node/workload responsibilities depend on the selected mode. Unlike a desktop cluster, cloud deployment needs cloud IAM/networking, registry access, durable managed storage, TLS/DNS, cost/security controls and failure-domain planning. This is explanatory context, not an approved PayFlow cloud deployment. Sources: [EKS overview](https://docs.aws.amazon.com/eks/latest/userguide/what-is-eks.html), [GKE overview](https://docs.cloud.google.com/kubernetes-engine/docs/concepts/kubernetes-engine-overview).

## Map Kubernetes objects onto our Spring applications

| Object | PayFlow role / beginner interpretation |
| --- | --- |
| Namespace | payflow groups application resource names; not by itself a security boundary |
| Pod | One application instance plus any deliberate helper containers, sharing Pod network |
| Deployment | Desired replica count/image/update policy; restarts/replaces Pods |
| Service (ClusterIP) | Stable DNS/virtual address selecting ready application Pods |
| ConfigMap | Nonsecret URLs, ports, timeout configuration |
| Secret | Private DB/machine credentials; base64 alone is not encryption; protect RBAC/storage/export |
| Requests / limits | Scheduling budget and runtime bounds; set JVM heap below memory limit for native overhead |
| Probes | Startup allowance, readiness for traffic, liveness for restart; different questions |
| HPA | Adjusts Deployment replicas from measured utilization, not 'make all code scalable' |

ConfigMaps/Secrets should override existing Spring properties, not rebuild images for every URL. No populated Secret manifests or .env files belong in Git. Gateway only requires JWT/upstream settings, not DB credentials. Payment's machine client additionally needs PAYFLOW_PAYMENT_SERVICE_SECRET privately.

## Actual deployed configuration


Source: [services/api-gateway/src/main/resources/application.yml](../../services/api-gateway/src/main/resources/application.yml) (lines 9–18; excerpt).

<!-- excerpt: services/api-gateway/src/main/resources/application.yml:9:18 -->
```yaml
            - id: payment-create
              uri: ${PAYFLOW_PAYMENT_SERVICE_URL:http://localhost:8081}
              predicates:
                - Path=/api/v1/payments
                - Method=POST
            - id: payment-retrieve
              uri: ${PAYFLOW_PAYMENT_SERVICE_URL:http://localhost:8081}
              predicates:
                - Path=/api/v1/payments/{paymentId}
                - Method=GET
```


Gateway PAYFLOW_PAYMENT_SERVICE_URL is http://payment-service:8081 and Payment PAYFLOW_MERCHANT_BASE_URL is http://merchant-service:8086. Both ClusterIP Services are deployed and verified. HTTP applications listen on Pod interfaces; Processor is a non-HTTP worker and has no Service.

Initially keep existing DB/broker/identity containers outside Kubernetes. A candidate JDBC URL is jdbc:postgresql://host.docker.internal:5432/payflow_payment (other databases retain their names), supplied as SPRING_DATASOURCE_URL with private username/password. Initial Pod testing proved TCP/protocol reachability; chapters22/23 subsequently validated credentials against all four databases and actual application JDBC startup. Docker documents [host.docker.internal](https://docs.docker.com/desktop/features/networking/networking-how-tos/); actual local Pod connectivity is now verified; cloud networking remains outside scope.

## Preserve Kafka before solving networking

[docker-compose.yml](../../docker-compose.yml) publishes external 9092 and advertises `INTERNAL://kafka:29092,EXTERNAL://localhost:9092`. Bootstrap is only the first connection: broker metadata returns the advertised address. A Pod bootstrapping host.docker.internal:9092 will later connect to its own localhost9092 and fail. Docker DNS kafka:29092 is not automatically reachable through Kubernetes DNS, and 29092 is not host-published.

The prior broker admin inspection reported **active logDir /tmp/kafka-logs** while the named-volume mount is **/var/lib/kafka/data**. Do not recreate/restart Kafka or change Compose as a side effect of deployment. The subsequent approved Milestone 2 implemented an additive TCP bridge to the existing internal listener and an ExternalName alias, without replacing the broker. Advertised kafka:29092 reconnect passed. ExternalName alone neither rewrites Kafka metadata nor exposes an unpublished port; the bridge supplies transport. Storage preservation remains unresolved despite working networking.

## Preserve OAuth issuer while changing transport reachability

[docker-compose.keycloak.yml](../../docker-compose.keycloak.yml) configures KC_HOSTNAME http://localhost:8180 and loopback-only host publishing. Existing tokens and membership issuer identity use http://localhost:8180/realms/payflow. Keep PAYFLOW_JWT_ISSUER exactly that value while configuring a **reachable** PAYFLOW_JWT_JWK_SET_URI. Payment can separately override PAYFLOW_TOKEN_URI for machine-token HTTP transport.

The decoder explicitly accepts separate issuer/JWKS configuration and still checks JwtIssuerValidator. Do not set expected issuer to an internal hostname, disable validation, edit memberships, or reimport Keycloak to solve a network issue. The 2026-11-16 Pod verified public discovery/JWKS through host.docker.internal:8180; Payment machine-token issuance and Merchant resolution were subsequently verified from Payment Pod in chapter23. This evidence comes from the diagnostic, not the image build. No realm repair is authorized by this chapter.

## Replicas, rollout, startup and probes

Start with one replica for Gateway, Merchant, Payment, Processor and Ledger. **One active Payment/Processor publisher across host and cluster**, not one per location. Their outboxes have no atomic claims. Use controlled handover and non-overlapping replacement (for example Recreate) so a default surge update does not run two publishers. Notification is deferred; do not apply its outstanding local migration.

Dependencies must be reachable first; then Merchant resolver, Payment, Processor/Ledger, and Gateway routing can be verified. Kubernetes does not provide Compose-style application readiness ordering by simply listing manifests. Retry/readiness behavior must be intentional. Schema startup may apply Liquibase changes: inspect applied history before starting, or explicitly disable migrations for a known matching schema; do not reset data.

Root GET /actuator/health is permitted. Prior health-group subpaths returned 401; they are not immediately usable kubelet HTTP probes. Initial HTTP startup/readiness can use root health, with dependency-independent TCP liveness; Gateway root health does not prove Payment connectivity. Processor needs a deliberate non-HTTP check or a separately approved observability addition. Do not make a DB outage trigger liveness restart loops.

Actual manifests use CPU 250m/memory 384Mi requests and CPU 1/memory 768Mi limits for all five applications, with 64Mi/128Mi ephemeral-storage requests/limits and bounded /tmp. JVM MaxRAMPercentage is 65. These remain initial, unmeasured budgets, not capacity guarantees. The larger 512Mi/1Gi backend preparation suggestion was not adopted. Tune only after measurements and resource review.

## Safe access and later scaling demonstration

Use private ClusterIP Services. The loopback port-forward to host 18080 avoids conflicting with the host Gateway 8080; do not expose internal resolver/management routes publicly. A port-forward of a Service selects one backing Pod, so it is suitable for manual verification but **not** a Gateway multi-replica load-distribution demonstration.

Phases 1–3 are completed with the evidence above; phases 4–6 remain future approval/work:

1. Verify cluster and Pod-to-host DB/JWKS/Kafka reachability without replacing dependencies.
2. Create minimal manifests/secrets/probes and controlled single-instance application handover.
3. Verify one authenticated payment through cluster Gateway, real outboxes/Kafka, Payment status and exactly one balanced journal.
4. Verify/install compatible Metrics Server; require healthy metrics.k8s.io and kubectl top.
5. Gateway-only HPA, suggested min 1/max 3 and CPU target 60% against explicit requests; never Payment/Processor HPA yet.
6. Bounded k6 authenticated GET load through in-cluster Gateway Service with multiple connections; private short-lived user token, latency/errors/replica/CPU observations. No arbitrary payment flood or fabricated CPU work. Stop for downstream saturation; HPA does not prove whole-system throughput improvement.

See [Kubernetes autoscaling concepts](https://kubernetes.io/docs/concepts/workloads/autoscaling/). Neither Metrics Server presence nor usable HPA metrics has been established for this project. Do not add insecure kubelet TLS flags or unbounded requests by default.

## Read-only verification commands (not run by this recovery)

```sh
kubectl config get-contexts
kubectl --context docker-desktop get nodes -o wide
kubectl --context docker-desktop get namespace payflow
kubectl --context docker-desktop -n payflow get deployments,pods,services,hpa
kubectl --context docker-desktop get apiservices
```

`kubectl top pods -n payflow` becomes useful only once applications and metrics exist. There are intentionally no apply/create/delete/reset instructions in this recovery. Kubernetes automates restarts and placement; it cannot fix business idempotency, unsafe claims, issuer mismatch or unprotected broker storage.
