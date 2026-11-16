# 15 — Kubernetes image import and dependency network diagnostics

> Historical milestone evidence. Later recovery, activation and the single-payment
> audit are recorded in chapters20, 23 and 24; this chapter's boundary describes
> what had happened at its execution time, not the current resource inventory.


Executed **2026-11-16** against Docker Desktop Kubernetes, context `docker-desktop`, node `desktop-control-plane` Ready, v1.36.1, containerd 2.3.1, ARM64. Docker context: `desktop-linux`. Repository baseline: committed/pushed `b32244f`. This is a preparation result, not an application deployment.

## What changed and what did not

Five existing application images were copied into the node's image cache. No image was rebuilt and no PayFlow application process was started. Only the previously named completed debugger Pod and the one temporary diagnostic Pod were deleted. No Deployment, Service, EndpointSlice, Secret, persistent volume, broker setting, database record, topic, offset, identity configuration, or host Java process was changed.

New file: this learning note. Existing learning notes receive small current-state/index/handoff updates; no Java, POM, Dockerfile or infrastructure manifest is modified. Git changes remain uncommitted for review.

## Why Docker images were missing from crictl

An image is packaged filesystem/configuration; a running container is an instance of it. Docker Desktop's Docker Engine image store and its kind node's containerd/CRI store are distinct. Both can use containerd technology while still exposing different images. A successful `docker image ls` does not establish that kubelet can launch that image.

The **containerd namespace `k8s.io`** is the runtime's image/object namespace. It is not Kubernetes namespace `payflow`, which groups API resources such as Pods. Imported images are node-local, not restricted to the payflow namespace; import is neither scheduling nor deployment.

Initial `crictl images` had Kubernetes system images and busybox, but no PayFlow images. Node access was available without another privileged helper: `docker inspect desktop-control-plane` resolved the existing kind node even though it was hidden from normal `docker ps`. `docker exec` here ran tooling inside that existing node; it did not restart it.

## Exact image import command and result

The named debugger `node-debugger-desktop-control-plane-qx425` was Succeeded, exit 0; it was deleted first:

```sh
kubectl --context docker-desktop -n default delete pod node-debugger-desktop-control-plane-qx425 --ignore-not-found=true --wait=true --timeout=30s
```

Output: `pod "node-debugger-desktop-control-plane-qx425" deleted from default namespace`.

The import was streamed without an intermediate archive, registry, Docker socket mount or privileged Pod:

```sh
set -o pipefail
docker image save --platform linux/arm64 payflow-api-gateway:local payflow-merchant-service:local payflow-payment-service:local payflow-transaction-processor:local payflow-ledger-service:local | docker exec -i desktop-control-plane ctr -n k8s.io images import --local --platform linux/arm64 -
docker exec desktop-control-plane crictl images
```

`save` exports existing images, `exec -i` streams stdin to existing node tooling, `ctr ... import` populates/unpacks the CRI-visible image store. `--platform linux/arm64` matches node `aarch64`; `--local` selects containerd's local import implementation. All five imports printed `unpacking docker.io/library/payflow-...:local ... done`.

| Imported tag (prefix docker.io/library/) | Result | Full crictl image ID |
| --- | --- | --- |
| payflow-api-gateway:local | PASS | sha256:0389d442500fb88691c894312f7bafdf531f60e9c98e219e68d29f57303fe39f |
| payflow-merchant-service:local | PASS | sha256:4af9a24c3e5409bd8eb09a0c22a45e0d48d980f55dc73cedd2289b3618ff279a |
| payflow-payment-service:local | PASS | sha256:359cd79cb13cf93d852d9628d6b0987f8a33835deb2717a1f8dda06484fbe8d5 |
| payflow-transaction-processor:local | PASS | sha256:0a74a22455d00472e6bc5a88578725125bec298bb3dfe386835b223ffe728f8b |
| payflow-ledger-service:local | PASS | sha256:cb083ea08538b5cd251c748cdb3a9a79b45d7b39e2c23df6337b3957745688a0 |

For each tag, `crictl inspecti -o json` confirmed ARM64 and eight filesystem diff IDs identical to Docker's `RootFS.Layers`. Runtime User and Entrypoint also matched. Docker/OCI index, platform manifest and CRI configuration IDs identify different objects; different hash strings alone do not mean the Java artifact changed.

Observed final table:

```text
docker.io/library/payflow-api-gateway             local  0389d442500fb  132MB
docker.io/library/payflow-ledger-service          local  cb083ea08538b  177MB
docker.io/library/payflow-merchant-service        local  4af9a24c3e540  178MB
docker.io/library/payflow-payment-service         local  359cd79cb13cf  179MB
docker.io/library/payflow-transaction-processor   local  0a74a22455d00  164MB
```

These are CRI display sizes; they need not equal Docker's index-inclusive byte counts. Node cache imports can disappear on node replacement/reset. A future approved Deployment should reference the matching tag and explicit IfNotPresent/Never policy as appropriate; do not assume a public registry contains these private local names.

## The one restricted diagnostic Pod

Official image: `python:3.13-alpine@sha256:9ef1a599f863231c3d91e941389bfdc4a2d6070557243d54df1a4e57015b960e`, verified ARM64 support. Pull result: 17,395,231 bytes, about 9.48 seconds. Python standard library supplied DNS/TCP/HTTP and a small read-only Kafka Metadata client; no packages or tools were installed in the Pod.

The following is the **actual submitted Pod specification**, rendered as YAML from the submitted JSON. It is documentation, not a deployed manifest file. The literal command is included so behavior is reviewable. Re-executing requires approval; this task created exactly one such Pod.

```yaml
apiVersion: "v1"
kind: "Pod"
metadata:
  name: "payflow-preparation-diagnostic"
  namespace: "payflow"
  labels:
    app.kubernetes.io/name: "payflow-preparation-diagnostic"
spec:
  restartPolicy: "Never"
  activeDeadlineSeconds: 300
  terminationGracePeriodSeconds: 5
  automountServiceAccountToken: false
  enableServiceLinks: false
  securityContext:
    runAsNonRoot: true
    runAsUser: 65532
    runAsGroup: 65532
    seccompProfile:
      type: "RuntimeDefault"
  containers:
    -
      name: "diagnostic"
      image: "python:3.13-alpine@sha256:9ef1a599f863231c3d91e941389bfdc4a2d6070557243d54df1a4e57015b960e"
      imagePullPolicy: "IfNotPresent"
      command:
        - "python"
        - "-u"
        - "-c"
        - |
          import json, os, socket, struct, urllib.request, urllib.parse
          TIMEOUT = 3
          socket.setdefaulttimeout(TIMEOUT)
          results = []
          def check(name, action):
              try:
                  detail = action()
                  result = {"test": name, "result": "PASS", "detail": detail}
              except Exception as exc:
                  result = {"test": name, "result": "FAIL", "error": type(exc).__name__ + ": " + str(exc)}
              results.append(result)
              print(json.dumps(result), flush=True)
          def dns(host):
              return sorted({item[4][0] for item in socket.getaddrinfo(host, None)})
          def tcp(host, port):
              with socket.create_connection((host, port), TIMEOUT):
                  return {"host": host, "port": port}
          def receive(sock, length):
              value = b""
              while len(value) < length:
                  part = sock.recv(length - len(value))
                  if not part:
                      raise RuntimeError("Connection closed before complete protocol response")
                  value += part
              return value
          def postgres(host):
              with socket.create_connection((host, 5432), TIMEOUT) as conn:
                  conn.sendall(struct.pack(">ii", 8, 80877103))
                  reply = receive(conn, 1)
                  if reply not in (b"S", b"N"):
                      raise RuntimeError("Unexpected PostgreSQL SSLRequest response")
                  return {"host": host, "port": 5432, "postgres_protocol": True, "tls_supported": reply == b"S", "authenticated": False}
          class Reader:
              def __init__(self, value):
                  self.value, self.pos = value, 0
              def number(self, fmt):
                  size = struct.calcsize(fmt)
                  value = struct.unpack_from(fmt, self.value, self.pos)[0]
                  self.pos += size
                  return value
              def i(self):
                  return self.number(">i")
              def h(self):
                  return self.number(">h")
              def string(self):
                  size = self.h()
                  if size == -1:
                      return None
                  if size < 0 or self.pos + size > len(self.value):
                      raise RuntimeError("Invalid Kafka string")
                  value = self.value[self.pos:self.pos + size].decode()
                  self.pos += size
                  return value
              def integers(self):
                  size = self.i()
                  if size < 0 or size > 1000:
                      raise RuntimeError("Invalid Kafka integer array")
                  return [self.i() for _ in range(size)]
          def kafka(host, port, follow=True):
              client = b"payflow-readonly-preparation"
              topics = [b"payment-events", b"payment-processed"]
              body = struct.pack(">i", len(topics))
              for topic in topics:
                  body += struct.pack(">h", len(topic)) + topic
              body += b"\x00\x00\x00"  # auto-create and authorization flags false
              message = struct.pack(">hhih", 3, 8, 1001, len(client)) + client + body
              with socket.create_connection((host, port), TIMEOUT) as conn:
                  conn.sendall(struct.pack(">i", len(message)) + message)
                  size = struct.unpack(">i", receive(conn, 4))[0]
                  if not 0 < size <= 2_000_000:
                      raise RuntimeError("Invalid Kafka response length")
                  reader = Reader(receive(conn, size))
              if reader.i() != 1001:
                  raise RuntimeError("Unexpected Kafka correlation ID")
              reader.i()  # throttle time
              broker_count = reader.i()
              if not 0 < broker_count <= 20:
                  raise RuntimeError("Invalid Kafka broker count")
              brokers = []
              for _ in range(broker_count):
                  broker = {"node_id": reader.i(), "host": reader.string(), "port": reader.i()}
                  reader.string()  # rack
                  brokers.append(broker)
              cluster, controller = reader.string(), reader.i()
              topic_count = reader.i()
              if not 0 <= topic_count <= 100:
                  raise RuntimeError("Invalid Kafka topic count")
              topic_details = []
              for _ in range(topic_count):
                  error, name = reader.h(), reader.string()
                  reader.number(">?")  # is_internal
                  partitions = reader.i()
                  for _ in range(partitions):
                      reader.h(); reader.i(); reader.i(); reader.i()
                      reader.integers(); reader.integers(); reader.integers()
                  reader.i()  # topic authorized operations
                  topic_details.append({"name": name, "error_code": error, "partitions": partitions})
              reader.i()  # cluster authorized operations
              if any(t["error_code"] != 0 for t in topic_details):
                  raise RuntimeError("Kafka metadata topic error: " + str(topic_details))
              detail = {"bootstrap": str(host) + ":" + str(port), "metadata_version": 8,
                        "brokers": brokers, "topics": topic_details, "controller": controller}
              if follow:
                  detail["advertised_endpoint_checks"] = []
                  for broker in brokers:
                      try:
                          kafka(broker["host"], broker["port"], False)
                          detail["advertised_endpoint_checks"].append({"host": broker["host"], "port": broker["port"], "result": "PASS"})
                      except Exception as exc:
                          detail["advertised_endpoint_checks"].append({"host": broker["host"], "port": broker["port"], "result": "FAIL", "error": str(exc)})
              return detail
          http = urllib.request.build_opener(urllib.request.ProxyHandler({}))
          def get_json(url):
              with http.open(url, timeout=TIMEOUT) as response:
                  if response.status != 200:
                      raise RuntimeError("Unexpected HTTP status " + str(response.status))
                  return json.load(response)
          def keycloak(base):
              discovery = get_json(base + "/realms/payflow/.well-known/openid-configuration")
              issuer = discovery["issuer"]
              if issuer != "http://localhost:8180/realms/payflow":
                  raise RuntimeError("Unexpected issuer: " + issuer)
              public_jwks = discovery["jwks_uri"]
              reachable_jwks = base + urllib.parse.urlsplit(public_jwks).path
              keys = get_json(reachable_jwks)
              if not keys.get("keys"):
                  raise RuntimeError("Empty JWKS")
              return {"reachable_discovery": base + "/realms/payflow/.well-known/openid-configuration",
                      "issuer": issuer, "discovery_jwks_uri": public_jwks,
                      "reachable_jwks": reachable_jwks, "public_key_count": len(keys["keys"])}
          print(json.dumps({"uid": os.getuid(), "gid": os.getgid(), "purpose": "read-only preparation; no login, data writes, Kafka produce/consume/offset commit"}))
          for host in ["kubernetes.default.svc.cluster.local", "host.docker.internal", "postgres", "kafka", "keycloak"]:
              check("DNS " + host, lambda host=host: dns(host))
          for host in ["host.docker.internal", "172.18.0.4"]:
              check("PostgreSQL " + host, lambda host=host: postgres(host))
          for host, port in [("host.docker.internal", 9092), ("172.18.0.3", 29092)]:
              check("Kafka TCP " + host + ":" + str(port), lambda host=host, port=port: tcp(host, port))
              check("Kafka metadata " + host + ":" + str(port), lambda host=host, port=port: kafka(host, port))
          for base in ["http://host.docker.internal:8180", "http://172.19.0.3:8080"]:
              check("Keycloak discovery/JWKS " + base, lambda base=base: keycloak(base))
          print(json.dumps({"completed": len(results), "passed": sum(r["result"] == "PASS" for r in results), "failed": sum(r["result"] == "FAIL" for r in results)}))
      env:
        -
          name: "PYTHONDONTWRITEBYTECODE"
          value: "1"
      resources:
        requests:
          cpu: "50m"
          memory: "32Mi"
        limits:
          cpu: "250m"
          memory: "128Mi"
      securityContext:
        allowPrivilegeEscalation: false
        readOnlyRootFilesystem: true
        capabilities:
          drop:
            - "ALL"
```

Important configuration:
- UID/GID 65532, runAsNonRoot, RuntimeDefault seccomp, dropped ALL capabilities, no privilege escalation.
- Read-only root filesystem, no volumes/mounts/hostPath/host namespace access.
- No service-account token, credentials or Docker socket.
- Requests 50m CPU / 32Mi; limits 250m CPU / 128Mi; active deadline 300 seconds; restart Never.
- Metadata API key 3/version 8 reads only existing topic metadata, with auto-creation false. It never sends Produce, Fetch, OffsetCommit or topic administration requests.
- PostgreSQL sends only SSLRequest and reads S/N; no authentication or SQL.
- Keycloak uses only unauthenticated discovery/JWKS GET; no token/login/admin request.

Executed resource commands:

```sh
kubectl --context docker-desktop create -f -
kubectl --context docker-desktop -n payflow get pod payflow-preparation-diagnostic -o wide
kubectl --context docker-desktop -n payflow get events --field-selector involvedObject.name=payflow-preparation-diagnostic --sort-by=.lastTimestamp
kubectl --context docker-desktop -n payflow logs payflow-preparation-diagnostic
```

The first command received the specification above via stdin. Pod IP was `10.244.0.5`. Status became Succeeded, restartCount0; runtime identity inspection confirmed UID/GID 65532 and no volumes/token.

## Actual output, including failures

```jsonl
{"uid": 65532, "gid": 65532, "purpose": "read-only preparation; no login, data writes, Kafka produce/consume/offset commit"}
{"test": "DNS kubernetes.default.svc.cluster.local", "result": "PASS", "detail": ["10.96.0.1"]}
{"test": "DNS host.docker.internal", "result": "PASS", "detail": ["192.168.65.254"]}
{"test": "DNS postgres", "result": "FAIL", "error": "gaierror: [Errno -2] Name does not resolve"}
{"test": "DNS kafka", "result": "FAIL", "error": "gaierror: [Errno -2] Name does not resolve"}
{"test": "DNS keycloak", "result": "FAIL", "error": "gaierror: [Errno -2] Name does not resolve"}
{"test": "PostgreSQL host.docker.internal", "result": "PASS", "detail": {"host": "host.docker.internal", "port": 5432, "postgres_protocol": true, "tls_supported": false, "authenticated": false}}
{"test": "PostgreSQL 172.18.0.4", "result": "PASS", "detail": {"host": "172.18.0.4", "port": 5432, "postgres_protocol": true, "tls_supported": false, "authenticated": false}}
{"test": "Kafka TCP host.docker.internal:9092", "result": "PASS", "detail": {"host": "host.docker.internal", "port": 9092}}
{"test": "Kafka metadata host.docker.internal:9092", "result": "PASS", "detail": {"bootstrap": "host.docker.internal:9092", "metadata_version": 8, "brokers": [{"node_id": 1, "host": "localhost", "port": 9092}], "topics": [{"name": "payment-events", "error_code": 0, "partitions": 3}, {"name": "payment-processed", "error_code": 0, "partitions": 3}], "controller": 1, "advertised_endpoint_checks": [{"host": "localhost", "port": 9092, "result": "FAIL", "error": "[Errno 111] Connection refused"}]}}
{"test": "Kafka TCP 172.18.0.3:29092", "result": "FAIL", "error": "TimeoutError: timed out"}
{"test": "Kafka metadata 172.18.0.3:29092", "result": "FAIL", "error": "TimeoutError: timed out"}
{"test": "Keycloak discovery/JWKS http://host.docker.internal:8180", "result": "PASS", "detail": {"reachable_discovery": "http://host.docker.internal:8180/realms/payflow/.well-known/openid-configuration", "issuer": "http://localhost:8180/realms/payflow", "discovery_jwks_uri": "http://localhost:8180/realms/payflow/protocol/openid-connect/certs", "reachable_jwks": "http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/certs", "public_key_count": 2}}
{"test": "Keycloak discovery/JWKS http://172.19.0.3:8080", "result": "PASS", "detail": {"reachable_discovery": "http://172.19.0.3:8080/realms/payflow/.well-known/openid-configuration", "issuer": "http://localhost:8180/realms/payflow", "discovery_jwks_uri": "http://localhost:8180/realms/payflow/protocol/openid-connect/certs", "reachable_jwks": "http://172.19.0.3:8080/realms/payflow/protocol/openid-connect/certs", "public_key_count": 2}}
{"completed": 13, "passed": 8, "failed": 5}
```

The script completed 13 top-level probes: 8 PASS, 5 FAIL. **Succeeded means the diagnostic script completed, not that all dependencies are ready.** Kafka advertised-endpoint failure is nested inside a successful metadata response and must not be hidden by the top-level count.

| Requirement | Result | Interpretation |
| --- | --- | --- |
| Cluster DNS | PASS | kubernetes.default.svc resolves 10.96.0.1 |
| Host DNS | PASS | host.docker.internal resolves 192.168.65.254 |
| postgres/kafka/keycloak short DNS | FAIL (expected) | No Services were created; Docker Compose DNS does not automatically become Kubernetes DNS |
| PostgreSQL host.docker.internal:5432 | PASS TCP/protocol | Recognizable SSLRequest response; TLS not offered; authentication/SQL/JDBC untested |
| PostgreSQL 172.18.0.4:5432 | PASS TCP/protocol | Reachable current container IP, not a durable hostname |
| Kafka host.docker.internal:9092 | PASS TCP + metadata | Broker 1, both payment topics found, 3 partitions each, errorCode 0 |
| Advertised localhost:9092 | FAIL | Refused inside diagnostic Pod; unusable advertised endpoint for normal clients |
| Kafka 172.18.0.3:29092 | FAIL TCP + metadata | Timed out; do not assume direct internal-listener routing works |
| Keycloak host.docker.internal:8180 | PASS discovery + JWKS | Canonical issuer preserved; 2 public signing keys fetched using reachable transport |
| Keycloak 172.19.0.3:8080 | PASS discovery + JWKS | Direct current-IP path also works; not a durable deployment address |

## Kafka: why an open port is insufficient

A client connects to bootstrap, reads broker metadata, then uses the returned broker host/port. The external path returned `localhost:9092`: inside a Pod localhost is the Pod itself. A successful bootstrap socket and metadata response therefore do not prove usable Kafka client networking.

An additional read-only check from the existing broker container verified its internal listener works **within the Docker network**:

```sh
docker exec payflow-kafka /opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server kafka:29092
docker exec payflow-kafka /opt/kafka/bin/kafka-log-dirs.sh --bootstrap-server localhost:9092 --describe --broker-list 1
```

Relevant outputs: `kafka:29092 (id: 1 ...)`, Metadata versions 0–13; active directory `/tmp/kafka-logs`, error null. API-versions output lists available operations, not operations executed by the diagnostic. Kafka remains unmodified; the named volume still mounts /var/lib/kafka/data, so recreation remains unsafe.

## Keycloak: identity is not the transport address

Verified issuer:
`http://localhost:8180/realms/payflow`.

Discovery advertises JWKS:
`http://localhost:8180/realms/payflow/protocol/openid-connect/certs`.

Verified reachable JWKS from Pod:
`http://host.docker.internal:8180/realms/payflow/protocol/openid-connect/certs`.

Future PAYFLOW_JWT_ISSUER must retain the canonical issuer; PAYFLOW_JWT_JWK_SET_URI may use the reachable host transport. Payment's PAYFLOW_TOKEN_URI can be configured separately using that reachable origin/token path, but authenticated issuance was not tested here. Public key retrieval and issuer equality are not a new signed-JWT authorization test. Existing [KeycloakAccessTokens](../../shared/security-support/src/main/java/com/innocodes/payflow/security/KeycloakAccessTokens.java) validates signature/issuer/audience independently.

The previous audit treated loopback-published Keycloak reachability as unknown. This Pod test now proves the host.docker.internal route works in this Docker Desktop environment; do not generalize it to every Kubernetes cluster.

## Cleanup and preserved dependencies

```sh
kubectl --context docker-desktop -n payflow delete pod payflow-preparation-diagnostic --wait=true --timeout=30s
kubectl --context docker-desktop -n payflow get pods,deployments,services,endpointslices,secrets
kubectl --context docker-desktop -n default get pod node-debugger-desktop-control-plane-qx425 --ignore-not-found
docker inspect --format '{{.Id}} {{.Name}} Running={{.State.Running}} StartedAt={{.State.StartedAt}}' payflow-postgres payflow-kafka payflow-kafka-ui payflow-identity-keycloak-1 payflow-identity-keycloak-db-1
```

Output: diagnostic Pod deleted; no resources found in payflow; named debugger absent. Original running IDs:
- PostgreSQL e2bae529b2cf; started 2026-11-13T05:15:24.798783632Z.
- Kafka 63bd41febbf5; started 2026-11-13T05:15:24.797261382Z.
- Kafka UI 7677f7d2910a; started 2026-11-13T05:14:41.323817375Z.
- Keycloak 9d85be22cb43; started 2026-11-13T09:41:12.032784596Z.
- Keycloak DB 40cdca77a409; started 2026-11-13T09:41:11.802078888Z.

Their IDs match the initial inspection; uptime/start timestamps confirm no restart. Host Payment PID 7462 still listens on 127.0.0.1:8081; Processor PID 7465 remains present. Neither was started/stopped by this task.

## How the pieces interacted

Mac Docker image store → archive stream → existing kind node ctr import → CRI-visible image cache. No application execution on that path.

One restricted Pod → CoreDNS/host.docker.internal → existing published DB/Keycloak/Kafka ports. PostgreSQL answered protocol negotiation; Keycloak supplied public identity metadata/keys. Kafka supplied metadata whose broker address was unusable from the Pod. This exercised infrastructure paths, not Gateway→Payment→Merchant→Kafka→Ledger processing.

## Exact blockers and next milestone proposal

1. Kafka is not ready for ordinary Pod clients: external metadata points to localhost and direct internal 29092 timed out. A selectorless Service pointing at the same failing 172.18.0.3:29092 endpoint cannot repair network reachability.
2. Review an **additive TCP bridge on the existing Docker Kafka network** forwarding a cluster-reachable host port 29092 to broker kafka:29092, without broker/Compose reconfiguration or recreation. After separate approval, namespace DNS alias kafka could resolve to the reachable bridge host so advertised kafka:29092 works. Verify metadata and follow-up connections before any application deployment.
3. PostgreSQL can use host.docker.internal:5432 and Keycloak JWKS can use host.docker.internal:8180; existing credentials/issuer remain unchanged. No production TLS or DB-login test is claimed.
4. Payment/Processor must each keep one active publisher total; host processes are still present. Image import does not authorize starting Kubernetes copies. A later approved non-overlapping handover is required; no HPA for those services.
5. Gateway application deployment, real cluster payment E2E, Metrics Server, k6/HPA and local Notification remain future work.

Do not implement the bridge, alias Service, workloads or Secrets until review. This preparation milestone is complete with a documented **Kafka blocker**, not a claim that all application networking is solved.

## References

- [Docker Desktop kind provisioning](https://docs.docker.com/desktop/use-desktop/kubernetes/)
- [Kubernetes security contexts](https://kubernetes.io/docs/tasks/configure-pod-container/security-context/)
- [Kafka protocol: Metadata v8](https://kafka.apache.org/protocol.html)

## Later Milestone 2 result

The failures above remain the actual first preparation result. A later same-day [Kafka-only bridge milestone](16-kafka-networking-bridge.md) added a separate non-root TCP helper and kafka ExternalName alias, with no broker restart/reconfiguration. A new restricted metadata-only Pod passed all 4 checks, including a distinct connection to advertised kafka:29092, and was removed. The helper/alias remain intentionally; no application workloads were deployed. The underlying logDir/volume mismatch and single-publisher restriction remain unchanged.
