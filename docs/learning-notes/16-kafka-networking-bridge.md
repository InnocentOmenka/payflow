# 16 — Kafka networking: additive bridge and broker follow-up

> Historical milestone evidence. Later recovery, activation and the single-payment
> audit are recorded in chapters20, 23 and 24; this chapter's boundary describes
> what had happened at its execution time, not the current resource inventory.


Executed **2026-11-16**, Docker Desktop Kubernetes v1.36.1, namespace payflow, HEAD b32244f. This is Kafka networking only: no Java application images were started, no Deployments created, no dependency containers replaced, and no commit/push made.

## Why the old client path failed

The external bootstrap at host.docker.internal:9092 answered TCP and Metadata, but returned localhost:9092. Inside a Pod, localhost means that Pod, not the broker. Direct 172.18.0.3:29092 had timed out. A Kubernetes Service pointing at that unreachable address cannot repair its transport route.

Read-only inspection confirmed the broker's INTERNAL listener works within payflow_default and advertises kafka:29092. Active logDir remains /tmp/kafka-logs, outside the named-volume mount /var/lib/kafka/data. The solution must avoid Kafka restart/recreation/reconfiguration.

## Additive design, presented before execution

```text
Pod -> DNS kafka.payflow.svc.cluster.local
    -> ExternalName CNAME host.docker.internal
    -> Docker Desktop host192.168.65.254:29092
    -> loopback-published new socat bridge
    -> existing payflow_default network -> existing INTERNAL kafka:29092
Metadata <- broker1 advertises kafka:29092
Pod -> NEW connection to advertised kafka:29092 -> same working path
```

DNS fixes the advertised hostname; the bridge provides the missing network route. ExternalName does not proxy traffic or change ports. Host port 29092 matches the broker's advertised 29092. There is no broker Pod, EndpointSlice, NodePort, ConfigMap or Secret.

## Complete actual files

### start-bridge.sh — only the new helper

Source: [infra/kubernetes/kafka-networking/start-bridge.sh](../../infra/kubernetes/kafka-networking/start-bridge.sh).

<!-- excerpt: infra/kubernetes/kafka-networking/start-bridge.sh:1:23 -->
```sh
#!/bin/sh
set -eu

# Add only a forwarding helper; never replace the broker or change Compose.
if [ "$(docker context show)" != "desktop-linux" ]; then
    printf '%s\n' 'Expected Docker context desktop-linux; no changes made.' >&2
    exit 1
fi
docker network inspect payflow_default >/dev/null
if docker container inspect payflow-kafka-bridge >/dev/null 2>&1; then
    printf '%s\n' 'payflow-kafka-bridge already exists; inspect it rather than replacing it.' >&2
    exit 1
fi

docker run --detach --rm --name payflow-kafka-bridge \
    --network payflow_default --publish 127.0.0.1:29092:29092 \
    --user 65532:65532 --read-only --cap-drop ALL \
    --security-opt no-new-privileges:true \
    --pids-limit 64 --memory 32m --cpus 0.25 \
    --label com.innocodes.payflow.scope=kafka-networking \
    --entrypoint socat \
    alpine/socat@sha256:71131702f671a88b3808a70b7330f9679cd9b9933adcafadc191508edfe55bba \
    TCP-LISTEN:29092,fork,reuseaddr TCP:kafka:29092
```

The script refuses the wrong Docker context or an existing helper name. It never runs Compose or replaces another container. Image digest/ARM64 support were inspected before execution. No new image was built.

User 65532, read-only root, dropped ALL capabilities, no-new-privileges, no volumes/socket/host networking, and process/CPU/memory limits restrict the helper. Port publication is only 127.0.0.1; the Docker Desktop route from Pods was then tested. --rm removes only this helper when stopped. It has no automatic restart policy and remains intentionally running after the test.

### kafka-service.yaml — namespace DNS alias

Source: [infra/kubernetes/kafka-networking/kafka-service.yaml](../../infra/kubernetes/kafka-networking/kafka-service.yaml).

<!-- excerpt: infra/kubernetes/kafka-networking/kafka-service.yaml:1:14 -->
```yaml
apiVersion: v1
kind: Service
metadata:
  name: kafka
  namespace: payflow
  labels:
    app.kubernetes.io/part-of: payflow-kafka-networking
spec:
  type: ExternalName
  externalName: host.docker.internal
  ports:
    - name: kafka-internal
      port: 29092
      protocol: TCP
```

This creates only Service/kafka in payflow. CoreDNS returns a CNAME to host.docker.internal; there is no ClusterIP, selector or backend Pod. The broker still resolves kafka in its own Docker network; the client resolves kafka in Kubernetes. The same name reaches the same INTERNAL listener through the bridge.

### kafka-readiness.py — metadata-only checks

Source: [infra/kubernetes/kafka-networking/kafka-readiness.py](../../infra/kubernetes/kafka-networking/kafka-readiness.py).

<!-- excerpt: infra/kubernetes/kafka-networking/kafka-readiness.py:1:131 -->
```python
"""Read-only Kafka Metadata v8 checks; no produce, consume or offset operations."""

import json
import socket
import struct
import sys

TIMEOUT = 3
socket.setdefaulttimeout(TIMEOUT)

def receive(sock, length):
    value = b""
    while len(value) < length:
        part = sock.recv(length - len(value))
        if not part:
            raise RuntimeError("Connection closed before complete protocol response")
        value += part
    return value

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

def dns(host):
    return sorted({item[4][0] for item in socket.getaddrinfo(host, None)})


def metadata_with_followup():
    detail = kafka("kafka", 29092)
    if not all(b["host"] == "kafka" and b["port"] == 29092 for b in detail["brokers"]):
        raise RuntimeError("Unexpected advertised broker endpoint: " + str(detail))
    if not all(c["result"] == "PASS" for c in detail["advertised_endpoint_checks"]):
        raise RuntimeError("Advertised broker follow-up failed: " + str(detail))
    return detail


def check(name, action):
    try:
        result = {"test": name, "result": "PASS", "detail": action()}
    except Exception as error:
        result = {"test": name, "result": "FAIL", "error": str(error)}
    results.append(result)
    print(json.dumps(result), flush=True)


if __name__ == "__main__":
    results = []
    check("DNS kafka", lambda: dns("kafka"))
    check("DNS host.docker.internal", lambda: dns("host.docker.internal"))
    check("Kafka bootstrap metadata and advertised follow-up", metadata_with_followup)
    check("Direct host bridge metadata", lambda: kafka("host.docker.internal", 29092, False))
    passed = sum(item["result"] == "PASS" for item in results)
    print(json.dumps({"completed": len(results), "passed": passed, "failed": len(results) - passed}))
    sys.exit(0 if passed == len(results) else 1)
```

The standard-library client sends Metadata API key 3/version 8 for the two existing topics with auto-creation false. It parses correlation/broker/topic data and checks topic errors. It opens a distinct connection and requests metadata again using each advertised broker address. The wrapper exits nonzero unless those follow-ups pass and advertisements are kafka:29092. It performs no Produce, Fetch, consumer-group, topic-administration or offset operations.

## Executed commands and outputs

Read-only checks established existing networks, available names/port, healthy INTERNAL listener and original dependency identities:

```sh
docker ps --format '{{.ID}} {{.Names}} {{.Status}} {{.Ports}}'
docker network inspect payflow_default --format '{{json .IPAM.Config}}'
docker exec payflow-kafka /opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server kafka:29092
kubectl --context docker-desktop -n payflow get pods,services,endpointslices,deployments,secrets
```

Observed network 172.18.0.0/16, broker kafka:29092 id 1 healthy; no pre-existing bridge or kafka Service. API-versions lists available APIs, not Produce/Fetch operations executed by this task.

Creation:

```sh
sh infra/kubernetes/kafka-networking/start-bridge.sh
kubectl --context docker-desktop create -f infra/kubernetes/kafka-networking/kafka-service.yaml
```

Outputs: bridge b60864a757734a2950727489049a00405491693b9f62054686be7a46fc90704e, started 2026-11-16T09:10:09.793924381Z; service/kafka created.

```text
Running=true User=65532:65532 ReadOnly=true CapDrop=["ALL"]
Security=["no-new-privileges:true"] Mounts=[]
Ports={"29092/tcp":[{"HostIp":"127.0.0.1","HostPort":"29092"}]}
Host loopback bridge TCP: PASS
```

## Exact temporary restricted Pod creation

The test file is inserted into the command, avoiding a mounted volume, ConfigMap or image build. This is the actual command executed; it creates just one diagnostic Pod:

```sh
python3 - <<'PY' | kubectl --context docker-desktop create -f -
import json
from pathlib import Path
script=Path('infra/kubernetes/kafka-networking/kafka-readiness.py').read_text()
pod={'apiVersion':'v1','kind':'Pod','metadata':{'name':'payflow-kafka-readiness','namespace':'payflow','labels':{'app.kubernetes.io/part-of':'payflow-kafka-networking'}},'spec':{'restartPolicy':'Never','activeDeadlineSeconds':120,'terminationGracePeriodSeconds':5,'automountServiceAccountToken':False,'enableServiceLinks':False,'securityContext':{'runAsNonRoot':True,'runAsUser':65532,'runAsGroup':65532,'seccompProfile':{'type':'RuntimeDefault'}},'containers':[{'name':'diagnostic','image':'python:3.13-alpine@sha256:9ef1a599f863231c3d91e941389bfdc4a2d6070557243d54df1a4e57015b960e','imagePullPolicy':'IfNotPresent','command':['python','-u','-c',script],'env':[{'name':'PYTHONDONTWRITEBYTECODE','value':'1'}],'resources':{'requests':{'cpu':'50m','memory':'32Mi'},'limits':{'cpu':'250m','memory':'128Mi'}},'securityContext':{'allowPrivilegeEscalation':False,'readOnlyRootFilesystem':True,'capabilities':{'drop':['ALL']}}}]}}
print(json.dumps(pod))
PY
kubectl --context docker-desktop -n payflow logs payflow-kafka-readiness
```

Actual Pod IP 10.244.0.6; Succeeded, exit 0. Runtime inspection verified UID/GID 65532, dropped ALL capabilities, read-only root, no privilege escalation, no token or volumes. No privileged helper Pod was created.

## Actual probe output

```jsonl
{"test": "DNS kafka", "result": "PASS", "detail": ["192.168.65.254"]}
{"test": "DNS host.docker.internal", "result": "PASS", "detail": ["192.168.65.254"]}
{"test": "Kafka bootstrap metadata and advertised follow-up", "result": "PASS", "detail": {"bootstrap": "kafka:29092", "metadata_version": 8, "brokers": [{"node_id": 1, "host": "kafka", "port": 29092}], "topics": [{"name": "payment-events", "error_code": 0, "partitions": 3}, {"name": "payment-processed", "error_code": 0, "partitions": 3}], "controller": 1, "advertised_endpoint_checks": [{"host": "kafka", "port": 29092, "result": "PASS"}]}}
{"test": "Direct host bridge metadata", "result": "PASS", "detail": {"bootstrap": "host.docker.internal:29092", "metadata_version": 8, "brokers": [{"node_id": 1, "host": "kafka", "port": 29092}], "topics": [{"name": "payment-events", "error_code": 0, "partitions": 3}, {"name": "payment-processed", "error_code": 0, "partitions": 3}], "controller": 1}}
{"completed": 4, "passed": 4, "failed": 0}
```

| Check | Result | Evidence |
| --- | --- | --- |
| Shell/Python syntax | PASS | sh -n and ast.parse |
| Host bridge TCP | PASS | 127.0.0.1:29092 accepted socket |
| Namespace kafka DNS | PASS | Resolved 192.168.65.254 |
| Host alias DNS | PASS | Same address |
| Bootstrap through kafka:29092 | PASS | Broker 1; both existing topics error 0, 3 partitions |
| Advertised follow-up | PASS | A distinct Metadata connection to returned kafka:29092 succeeded |
| Direct bridge origin | PASS | host.docker.internal:29092 returned INTERNAL metadata |
| Pod security/cleanup | PASS | Restricted Pod exit 0, then deleted |
| Original dependencies | PASS | IDs/start timestamps unchanged; running |

The script's4/4 checks passed, zero failures. Metadata success proves TCP plus Kafka protocol and actual follow-up, not a producer/consumer throughput, TLS/SASL, Java-client or payment E2E test. No existing messages or offsets were read/changed by the probe.

## Cleanup and resources retained

Executed:

```sh
kubectl --context docker-desktop -n payflow delete pod payflow-kafka-readiness --wait=true --timeout=30s
kubectl --context docker-desktop -n payflow get pods,deployments,services,endpointslices,secrets
```

Output: diagnostic Pod deleted. Only service/kafka remained, ExternalName host.docker.internal, 29092/TCP, no selector/ClusterIP. No application Pods/Deployments, EndpointSlices or Secrets were created. Docker bridge remains intentionally running.

Original dependencies were checked before/after:

| Dependency | Original ID prefix | Unchanged start time UTC |
| --- | --- | --- |
| PostgreSQL | e2bae529b2cf | 2026-11-13T05:15:24.798783632Z |
| Kafka | 63bd41febbf5 | 2026-11-13T05:15:24.797261382Z |
| Kafka UI | 7677f7d2910a | 2026-11-13T05:14:41.323817375Z |
| Keycloak | 9d85be22cb43 | 2026-11-13T09:41:12.032784596Z |
| Keycloak DB | 40cdca77a409 | 2026-11-13T09:41:11.802078888Z |

Final broker log-dirs output: [('/tmp/kafka-logs', None)]. Networking does not repair this storage mismatch. No dependency container restart/recreation/configuration change occurred.

## Exact rollback plan — not executed

Inspect ownership before removing anything; labels must match this milestone:

```sh
kubectl --context docker-desktop -n payflow get service kafka -o yaml
docker inspect payflow-kafka-bridge --format '{{ index .Config.Labels "com.innocodes.payflow.scope" }}'
kubectl --context docker-desktop -n payflow delete service kafka
docker stop payflow-kafka-bridge
```

The --rm flag removes only the new helper after stop. Never target payflow-kafka or use Compose teardown. This removes the added access path without deleting broker data.

## Risks and next review boundary

This is a local single-broker PLAINTEXT solution, not production Kafka. It depends on Docker Desktop host routing and a manually started helper without automatic restart; verify availability after host/desktop changes. The bridge does not bind every LAN interface. No firewall/sysctl/CoreDNS reconfiguration was needed.

Payment/Processor must still each have only one active publisher across host and cluster because their outbox claims remain unsafe. No application launch is authorized by this networking result. Chapter15's PostgreSQL/Keycloak results remain unchanged; this Kafka-only task did not repeat or modify those connections.

Next: review this configuration/evidence, then separately approve Gateway-only application configuration/deployment with its imported image and existing security. Payment/Processor remain on the host until a controlled non-overlapping handover is approved. No application payment E2E, Metrics Server, k6 or HPA result is claimed. Nothing was committed or pushed.

[ExternalName behavior](https://kubernetes.io/docs/concepts/services-networking/service/) describes DNS CNAME only; the actual TCP hop is the separate helper. The [alpine/socat image](https://hub.docker.com/r/alpine/socat/) is digest-pinned, with no mounts or Docker socket here.

## Learning-note review changes

| File under docs/learning-notes/ | Before this milestone | After |
| --- | --- | --- |
| README.md | Initial Kafka blocker | Indexes chapter16 and passing bridge result |
| 13-kubernetes-preparation.md | Ordinary-client Kafka networking blocked | INTERNAL bridge/alias reconnect verified; applications still undeployed |
| 15-kubernetes-image-import-and-network-diagnostics.md | Historical failed probes | Original output preserved; pointer to later passing Milestone 2 |
| development-handoff.md | Bridge proposal awaiting test | 4/4 PASS, helper/alias retained, diagnostic removed, next approval boundary |
| VALIDATION.md | First preparation evidence | Adds network/preservation/cleanup results and 20-note consistency checks |
| 16-kafka-networking-bridge.md | Absent | Complete actual source/configuration, executed commands/output and rollback |

Use git diff for the tracked note changes; read chapters15/16 and the three infra files directly while untracked. Existing chapter05, IDE/AGENTS, docs/Postman and frontend changes were preserved and are not new changes from this Kafka task.
