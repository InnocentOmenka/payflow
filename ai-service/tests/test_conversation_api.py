import json
from datetime import datetime, timezone

import jwt
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import Session
from sqlalchemy.pool import StaticPool

from payflow_ai.main import create_app
from payflow_ai.persistence.conversations import Base
from payflow_ai.persistence.router import get_session
from tests.fakes import ScriptedProvider
from payflow_ai.llm.errors import ProviderTimeout


def test_conversation_authentication_and_isolation(settings, tmp_path):
    service = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    delegation = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    for filename, key in [("service.json", service), ("delegation.json", delegation)]:
        jwk = json.loads(jwt.algorithms.RSAAlgorithm.to_jwk(key.public_key()))
        jwk["kid"] = "key-1"
        (tmp_path / filename).write_text(json.dumps({"keys": [jwk]}))
    settings = settings.model_copy(update={
        "auth_service_issuer": "keycloak", "auth_delegation_issuer": "java", "auth_service_id": "facade",
        "auth_service_permission": "ai:invoke", "auth_service_jwks_path": str(tmp_path / "service.json"),
        "auth_delegation_jwks_path": str(tmp_path / "delegation.json"),
    })
    engine = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    provider = ScriptedProvider()
    app = create_app(settings, provider)
    def session_override():
        with Session(engine) as session:
            yield session
    app.dependency_overrides[get_session] = session_override
    now = int(datetime.now(timezone.utc).timestamp())
    def headers(customer="customer-a", tenant="tenant-a", scope="ai:conversation:write ai:conversation:read ai:conversation:delete", jti="jti-1", operation=None):
        service_claims = dict(iss="keycloak", aud="payflow-ai-api", azp="facade", scope="ai:invoke", nbf=now-1, exp=now+60)
        delegated_claims = dict(iss="java", aud="payflow-ai-api", sub=customer, tenant_id=tenant, azp="facade", scope=scope, iat=now, exp=now+60, jti=jti, request_id="request-123")
        if operation is not None:
            delegated_claims["operation"] = operation
        return {"Authorization": "Bearer " + jwt.encode(service_claims, service, algorithm="RS256", headers={"kid": "key-1"}),
                "X-Payflow-Authorization-Context": jwt.encode(delegated_claims, delegation, algorithm="RS256", headers={"kid": "key-1"}),
                "X-Correlation-ID": "request-123"}
    with TestClient(app) as client:
        assert client.post("/api/v1/conversations").status_code == 401
        assert client.post("/api/v1/conversations", headers=headers(scope="ai:conversation:read")).status_code == 401
        created = client.post("/api/v1/conversations", headers=headers())
        assert created.status_code == 201
        identifier = created.json()["id"]
        message = client.post(f"/api/v1/conversations/{identifier}/messages", headers=headers(), json={"content": "What is a pending payment?"})
        assert message.status_code == 201
        assert message.json()["role"] == "user"
        assert len(client.get(f"/api/v1/conversations/{identifier}/messages", headers=headers()).json()) == 1
        assert client.get(f"/api/v1/conversations/{identifier}/messages", headers=headers(customer="customer-b")).status_code == 404
        assert client.post(f"/api/v1/conversations/{identifier}/messages", headers=headers(), json={"content": "hello", "role": "system"}).status_code == 400
        reply_headers = headers(scope="ai:chat ai:conversation:write", jti="reply-1", operation="conversation:reply")
        reply_headers["Idempotency-Key"] = "message-1"
        answer = client.post(f"/api/v1/conversations/{identifier}/reply", headers=reply_headers, json={"content": "Explain pending"})
        assert answer.status_code == 200
        assert answer.json()["usage"]["total_tokens"] == 15
        assert client.post(f"/api/v1/conversations/{identifier}/reply", headers=reply_headers, json={"content": "Explain pending"}).status_code == 409
        retry = headers(scope="ai:chat ai:conversation:write", jti="reply-2", operation="conversation:reply")
        retry["Idempotency-Key"] = "message-1"
        assert client.post(f"/api/v1/conversations/{identifier}/reply", headers=retry, json={"content": "Explain pending"}).json() == answer.json()
        stream_headers = headers(scope="ai:chat ai:conversation:write", jti="reply-3", operation="conversation:reply")
        stream_headers["Idempotency-Key"] = "message-2"
        stream = client.post(f"/api/v1/conversations/{identifier}/reply/stream", headers=stream_headers, json={"content": "Explain failed"})
        assert stream.status_code == 200
        assert "event: delta" in stream.text and "event: done" in stream.text
        assert [message.role for message in provider.messages] == ["system", "user", "assistant", "user"] or [message.role for message in provider.messages] == ["system", "user", "user", "assistant", "user"]
        provider.error = ProviderTimeout("private detail")
        failure_headers = headers(scope="ai:chat ai:conversation:write", jti="reply-4", operation="conversation:reply")
        failure_headers["Idempotency-Key"] = "message-3"
        failure = client.post(f"/api/v1/conversations/{identifier}/reply", headers=failure_headers, json={"content": "Explain timeout"})
        assert failure.status_code == 504
        assert "private detail" not in failure.text
        assert all(m["content"] != "Explain timeout" for m in client.get(f"/api/v1/conversations/{identifier}/messages", headers=headers()).json())
        assert client.get(f"/api/v1/conversations/{identifier}", headers=headers()).status_code == 200
        assert client.get(f"/api/v1/conversations/{identifier}", headers=headers(customer="customer-b")).status_code == 404
        assert client.get(f"/api/v1/conversations/{identifier}", headers=headers(tenant="tenant-b")).status_code == 404
        assert client.delete(f"/api/v1/conversations/{identifier}", headers=headers(customer="customer-b")).status_code == 404
        assert client.delete(f"/api/v1/conversations/{identifier}", headers=headers()).status_code == 204
        assert client.get(f"/api/v1/conversations/{identifier}", headers=headers()).status_code == 404
    engine.dispose()
