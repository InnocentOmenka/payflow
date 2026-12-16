import json
from dataclasses import replace
from datetime import datetime, timedelta, timezone

from fastapi.testclient import TestClient
from sqlalchemy import create_engine, select
from sqlalchemy.orm import Session
from sqlalchemy.pool import StaticPool

from payflow_ai.documents.models import Document, DocumentChunk
from payflow_ai.documents.router import router
from payflow_ai.llm.models import Completion, TokenUsage
from payflow_ai.main import create_app
from payflow_ai.persistence.conversations import Base
from payflow_ai.persistence.retention import cleanup_batch
from payflow_ai.persistence.router import get_session
from payflow_ai.security.authorization import Principal


class Embeddings:
    customer_data_safe = True
    def embed(self, texts): return [[1.0, 0.0] for _ in texts]


class Provider:
    customer_data_safe = True
    async def complete(self, messages):
        data = json.loads(messages[1].content)
        evidence = data["evidence"][0]
        return Completion(content=json.dumps({"answer": "The document describes a pending payment.",
            "citations": [{"document_id": evidence["document_id"], "page": evidence["page"]}],
            "insufficient_evidence": False}), model="synthetic", usage=TokenUsage())


def test_private_rag_lifecycle_and_retention(settings):
    engine = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    app = create_app(settings, Provider(), embedding_provider=Embeddings())
    owner = Principal("customer-a", "tenant-a", "facade", frozenset({"ai:document:read", "ai:document:write", "ai:document:delete", "ai:chat"}), "request", "jti")
    active = [owner]
    for route in router.routes:
        for dependency in route.dependant.dependencies:
            if dependency.call is not get_session:
                app.dependency_overrides[dependency.call] = lambda: active[0]
    def session_override():
        with Session(engine) as session: yield session
    app.dependency_overrides[get_session] = session_override
    with TestClient(app) as client:
        created = client.post("/api/v1/documents", json={"pages": [{"page": 1, "text": "A pending payment is processing."}]})
        assert created.status_code == 201
        doc_id = created.json()["id"]
        response = client.post("/api/v1/rag/answers", json={"question": "What is pending?"})
        assert response.status_code == 200
        assert response.json()["citations"] == [{"document_id": doc_id, "page": 1}]
        active[0] = replace(owner, customer_id="customer-b")
        assert client.get(f"/api/v1/documents/{doc_id}").status_code == 404
        assert client.delete(f"/api/v1/documents/{doc_id}").status_code == 404
        assert client.post("/api/v1/rag/answers", json={"question": "What is pending?"}).json()["insufficient_evidence"] is True
        active[0] = replace(owner, tenant_id="tenant-b")
        assert client.get(f"/api/v1/documents/{doc_id}").status_code == 404
        active[0] = owner
        assert client.delete(f"/api/v1/documents/{doc_id}").status_code == 204
        assert client.post("/api/v1/rag/answers", json={"question": "What is pending?"}).json()["insufficient_evidence"] is True
    with Session(engine) as session:
        assert cleanup_batch(session) == 1
        session.commit()
        assert session.scalar(select(Document.id)) is None
        assert session.scalar(select(DocumentChunk.id)) is None
    engine.dispose()


def test_rag_rejects_external_provider(settings):
    from payflow_ai.llm.provider import OpenAiCompatibleProvider
    from payflow_ai.llm.provider import build_http_client
    app = create_app(settings, embedding_provider=Embeddings())
    engine = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(engine)
    owner = Principal("a", None, "facade", frozenset({"ai:chat", "ai:document:read"}), "request", "jti")
    for route in router.routes:
        for dependency in route.dependant.dependencies:
            if dependency.call is not get_session:
                app.dependency_overrides[dependency.call] = lambda: owner
    def session_override():
        with Session(engine) as session: yield session
    app.dependency_overrides[get_session] = session_override
    with TestClient(app) as client:
        response = client.post("/api/v1/rag/answers", json={"question": "What is a transfer?"})
        assert response.status_code == 503
        assert response.json()["code"] == "CUSTOMER_PROVIDER_DISABLED"
    engine.dispose()
