from __future__ import annotations

from payflow_ai.config import Settings
from payflow_ai.correlation import CORRELATION_PATTERN
from payflow_ai.main import create_app
from fastapi.testclient import TestClient

from tests.fakes import ScriptedProvider


def test_health_is_up(client: TestClient) -> None:
    response = client.get("/api/v1/health")

    assert response.status_code == 200
    assert response.json() == {"status": "up", "service": "payflow-ai", "version": "0.1.0"}


def test_health_does_not_require_credentials(settings: Settings) -> None:
    unconfigured = Settings(
        _env_file=None,
        environment="test",
        llm_base_url="https://llm.invalid/v1",
        llm_model="test-model",
        llm_api_key="",
    )
    app = create_app(unconfigured, ScriptedProvider())
    with TestClient(app) as test_client:
        assert test_client.get("/api/v1/health").status_code == 200


def test_ready_when_configured(client: TestClient) -> None:
    response = client.get("/api/v1/ready")

    assert response.status_code == 200
    assert response.json() == {
        "status": "ready",
        "checks": {"model": "ok", "credentials": "ok"},
    }


def test_not_ready_without_credentials(settings: Settings) -> None:
    unconfigured = settings.model_copy(update={"llm_api_key": settings.llm_api_key.__class__("")})
    app = create_app(unconfigured, ScriptedProvider())
    with TestClient(app) as test_client:
        response = test_client.get("/api/v1/ready")

    assert response.status_code == 503
    body = response.json()
    assert body["status"] == "not_ready"
    assert body["checks"]["credentials"] == "missing"
    assert body["checks"]["model"] == "ok"
    assert "test-key" not in response.text


def test_correlation_id_is_generated_and_echoed(client: TestClient) -> None:
    response = client.get("/api/v1/health")
    correlation_id = response.headers["x-correlation-id"]

    assert CORRELATION_PATTERN.fullmatch(correlation_id)


def test_valid_correlation_id_is_preserved(client: TestClient) -> None:
    response = client.get("/api/v1/health", headers={"X-Correlation-ID": "payflow-test-01"})

    assert response.headers["x-correlation-id"] == "payflow-test-01"


def test_unsafe_correlation_id_is_replaced(client: TestClient) -> None:
    response = client.get("/api/v1/health", headers={"X-Correlation-ID": "bad id"})
    correlation_id = response.headers["x-correlation-id"]

    assert correlation_id != "bad id"
    assert CORRELATION_PATTERN.fullmatch(correlation_id)
