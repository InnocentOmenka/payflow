# Local Kubernetes

The existing `payflow` namespace retains the merchant payment lifecycle. A separate
`payflow2` namespace runs the wallet, its PostgreSQL StatefulSet and PVC, Redis,
Prometheus, Grafana, Jaeger and a Kafka exporter. The Gateway routes the platform API
to `wallet-service.payflow2.svc.cluster.local:8087`. The issuer remains
`http://localhost:8180/realms/payflow2`; JWKS is reachable inside Pods using the host
address. Runtime credentials are in Kubernetes Secrets, provisioned from private
files and stdin. Fake provider mode is explicitly simulated.

The wallet runs one replica, with `imagePullPolicy: Never`, nonroot execution,
read-only root filesystem, a bounded writable temporary directory and startup,
readiness and liveness probes. The existing Gateway HPA targets CPU 60%, minimum
one and maximum three replicas. Its Deployment can briefly add a surge Pod during
rollout. Resource limits and probe settings are in `infra/kubernetes/payflow2/`.
The original Kafka, PostgreSQL and Keycloak containers were not recreated.

The Redis instance is nonpersistent and not authoritative for money. Its recovery
quarantine is intended to fail closed for one hour after loss of counters; see the
current verification report before relying on this setting. Network isolation,
Redis authentication/TLS, durable secret management, ingress TLS and high availability
still require production-specific design. A local laptop is not a production SLO.

To roll back, restore the prior Gateway image and configuration and stop new wallet
traffic. Preserve the wallet PVC, journals, pending intents, Kafka topics and offsets.
Investigate and reconcile uncertain provider requests by their original references.

The local metrics-server has experienced repeated one-second liveness probe
timeouts under contention, temporarily making `metrics.k8s.io` unavailable. A
separate strategic patch adjusted only its liveness/readiness timeouts to five
seconds; rollout and immediate metrics recovery were verified, but sustained
stability has not been demonstrated. The patch does not change the pre-existing
metrics-server manifest or Kafka/PostgreSQL/Keycloak containers.

The local `integration-r2` Processor and Payment images include the tested
transactional outbox claims. Their separate strategic image patches retain the
existing one-replica `Recreate` strategies. Apply only after confirming no host
publishers, no pending outbox rows, cached exact images and a suitable maintenance
window; `Recreate` deliberately causes brief service unavailability. Confirm
application startup and Kafka assignments before moving to the next service.
These claim locks prevent simultaneous selection but do not provide end-to-end
exactly-once delivery; the ack-to-commit failure window remains.
