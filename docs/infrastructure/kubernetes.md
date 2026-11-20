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

## GHCR images and coordinated manual rollout

After the `backend` workflow succeeds on a push to `main`, find the full commit SHA
in that run and its packages under the repository's **Packages** page. The workflow
publishes `ghcr.io/innocentomenka/payflow-wallet-service:<full-sha>` and
`ghcr.io/innocentomenka/payflow-api-gateway:<full-sha>`, each with AMD64 and ARM64
variants. A failed verification prevents publication; pull requests do not publish.
Package visibility and permissions are managed by GitHub. An existing package that
is not connected to this repository may need an administrator to grant the workflow
access. Publishing is not deployment, and successful publication is not yet verified
until a run actually completes.

These are manual instructions for a separately approved maintenance window. The
consumer URL migration removes old paths, so coordinate client updates and pause
consumer traffic until **both** services are updated. Allow in-flight requests to
finish. Do not restart Kafka, PostgreSQL or Keycloak; preserve database volumes,
Kafka topics and offsets. Record the current Deployment revisions and image names,
confirm the exact rollback images are still cached, and keep the Gateway HPA intact:

```sh
kubectl -n payflow2 rollout history deployment/wallet-service
kubectl -n payflow rollout history deployment/api-gateway
kubectl -n payflow2 get deployment wallet-service -o jsonpath='{.spec.template.spec.containers[0].image}{"\n"}'
kubectl -n payflow get deployment api-gateway -o jsonpath='{.spec.template.spec.containers[0].image}{"\n"}'
```

Set `PAYFLOW_IMAGE_SHA` to the full verified commit SHA and choose `PAYFLOW_PLATFORM`
to match the Kubernetes node (for this ARM Docker Desktop node, `linux/arm64`).
For public packages, pull directly. Private packages require package read access;
use an existing short-lived read credential with an isolated temporary Docker config,
then log out and remove that config. Never place credentials in command arguments,
Git or Kubernetes manifests.

For a private package, one temporary authentication option is shown below. Supply
an already-authorized, short-lived packages-read credential interactively; the
command never includes it in an argument. Keep the temporary `DOCKER_CONFIG` in
scope for the pull commands, then perform the cleanup shown afterward even if a
pull fails. Skip this block for public packages.

Run these blocks in Bash or zsh:

```sh
set -o pipefail
PAYFLOW_GHCR_CONFIG=$(mktemp -d "${TMPDIR:-/tmp}/payflow-ghcr.XXXXXX")
chmod 700 "$PAYFLOW_GHCR_CONFIG"
export DOCKER_CONFIG="$PAYFLOW_GHCR_CONFIG"
printf 'GitHub username: '
read -r PAYFLOW_GHCR_USER
printf 'Short-lived packages-read credential: '
read -rs PAYFLOW_GHCR_TOKEN
printf '\n'
printf '%s' "$PAYFLOW_GHCR_TOKEN" | docker login ghcr.io -u "$PAYFLOW_GHCR_USER" --password-stdin
unset PAYFLOW_GHCR_TOKEN
```

```sh
set -o pipefail
PAYFLOW_IMAGE_SHA='<full-commit-sha>'
PAYFLOW_PLATFORM='linux/arm64'
PAYFLOW_WALLET_IMAGE="ghcr.io/innocentomenka/payflow-wallet-service:$PAYFLOW_IMAGE_SHA"
PAYFLOW_GATEWAY_IMAGE="ghcr.io/innocentomenka/payflow-api-gateway:$PAYFLOW_IMAGE_SHA"
docker pull --platform "$PAYFLOW_PLATFORM" "$PAYFLOW_WALLET_IMAGE"
docker pull --platform "$PAYFLOW_PLATFORM" "$PAYFLOW_GATEWAY_IMAGE"
docker image save --platform "$PAYFLOW_PLATFORM" "$PAYFLOW_WALLET_IMAGE" | docker exec -i desktop-control-plane ctr -n k8s.io images import --local --platform "$PAYFLOW_PLATFORM" -
docker image save --platform "$PAYFLOW_PLATFORM" "$PAYFLOW_GATEWAY_IMAGE" | docker exec -i desktop-control-plane ctr -n k8s.io images import --local --platform "$PAYFLOW_PLATFORM" -
docker exec desktop-control-plane ctr -n k8s.io images ls
```

If the temporary private-package login was used, remove its credentials and config
immediately after pulling (also do this if a pull fails):

```sh
if [ -n "${PAYFLOW_GHCR_CONFIG:-}" ] && [ "${DOCKER_CONFIG:-}" = "$PAYFLOW_GHCR_CONFIG" ]; then
  docker logout ghcr.io
  rm -f "$PAYFLOW_GHCR_CONFIG/config.json"
  rmdir "$PAYFLOW_GHCR_CONFIG"
  unset DOCKER_CONFIG PAYFLOW_GHCR_CONFIG PAYFLOW_GHCR_USER
else
  printf 'Temporary Docker configuration is not active; no cleanup performed.\n' >&2
fi
```

Verify both exact tags and node architecture before proceeding. The existing
Deployments use `imagePullPolicy: Never`; importing into the node is necessary and
Docker Desktop's host image list alone is insufficient. For private pulls, establish
registry authentication only for the pull and clean up the temporary config; do not
create a persistent Kubernetes image-pull Secret.

With traffic paused, update Wallet first and then Gateway using the exact tags:

```sh
kubectl -n payflow2 set image deployment/wallet-service wallet-service="$PAYFLOW_WALLET_IMAGE"
kubectl -n payflow2 rollout status deployment/wallet-service --timeout=300s
kubectl -n payflow set image deployment/api-gateway api-gateway="$PAYFLOW_GATEWAY_IMAGE"
kubectl -n payflow rollout status deployment/api-gateway --timeout=600s
kubectl -n payflow2 get deployment wallet-service
kubectl -n payflow get deployment api-gateway
kubectl -n payflow get hpa api-gateway
```

Check health and readiness, an authenticated read via the new consumer routes,
unauthenticated rejection and existing privileged routes before resuming traffic.
Do not create a payment merely to validate deployment. If either rollout fails,
keep traffic paused and use `kubectl rollout undo deployment/<name> --to-revision=<recorded-revision>`
in each namespace to restore **both** previously recorded revisions; wait for both
rollouts and recheck the old client paths. Do not reset databases, offsets or journals.
