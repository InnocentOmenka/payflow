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
