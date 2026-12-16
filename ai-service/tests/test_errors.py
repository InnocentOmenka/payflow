from __future__ import annotations

import asyncio
import json
import logging

import pytest
from fastapi.testclient import TestClient

from payflow_ai.config import Settings
from payflow_ai.llm.errors import ProviderFailure, ProviderTimeout, ProviderUnavailable
from payflow_ai.main import create_app
from tests.fakes import ScriptedProvider


def _client(settings: Settings, error: BaseException) -> TestClient:
    app = create_app(settings, ScriptedProvider(error=error))
    return TestClient(app, raise_server_exceptions=False)


def test_provider_timeout_is_structured(settings: Settings) -> None:
    with _client(settings, ProviderTimeout("slow")) as client:
        response = client.post("/api/v1/chat", json={"question": "Hello"})

    assert response.status_code == 504
    body = response.json()
    assert body["code"] == "PROVIDER_TIMEOUT"
    assert body["message"] == "The assistant did not respond in time."
    assert "slow" not in response.text
    assert body["correlation_id"] == response.headers["x-correlation-id"]


def test_provider_unavailable_is_structured(settings: Settings) -> None:
    with _client(settings, ProviderUnavailable("down")) as client:
        response = client.post("/api/v1/chat", json={"question": "Hello"})

    assert response.status_code == 503
    assert response.json()["code"] == "PROVIDER_UNAVAILABLE"
    assert "down" not in response.text


def test_provider_failure_is_structured(settings: Settings) -> None:
    with _client(settings, ProviderFailure("upstream body must stay private")) as client:
        response = client.post("/api/v1/chat", json={"question": "Hello"})

    assert response.status_code == 502
    assert response.json()["code"] == "PROVIDER_ERROR"
    assert "upstream body" not in response.text


def test_unhandled_error_hides_exception_text(settings: Settings) -> None:
    with _client(settings, RuntimeError("boom-secret")) as client:
        response = client.post("/api/v1/chat", json={"question": "Hello"})

    assert response.status_code == 500
    assert response.json()["code"] == "INTERNAL_ERROR"
    assert "boom-secret" not in response.text
    assert "Traceback" not in response.text


def test_unknown_path_and_method(client: TestClient) -> None:
    missing = client.get("/api/v1/missing")
    wrong_method = client.get("/api/v1/chat")

    assert missing.status_code == 404
    assert missing.json()["code"] == "NOT_FOUND"
    assert wrong_method.status_code == 405
    assert wrong_method.json()["code"] == "METHOD_NOT_ALLOWED"


def test_docs_are_absent_in_production(settings: Settings) -> None:
    production = Settings(
        _env_file=None,
        environment="production",
        host="127.0.0.1",
        llm_base_url="https://llm.invalid/v1",
        llm_model="test-model",
        llm_api_key="test-key",
    )
    app = create_app(production, ScriptedProvider())
    with TestClient(app) as client:
        response = client.get("/api/v1/openapi.json")

    assert response.status_code == 404
    assert response.json()["code"] == "NOT_FOUND"


def test_oversized_body_is_rejected(settings: Settings, provider: ScriptedProvider) -> None:
    app = create_app(settings, provider)
    scope = {
        "type": "http",
        "asgi": {"version": "3.0"},
        "http_version": "1.1",
        "method": "POST",
        "scheme": "http",
        "path": "/api/v1/chat",
        "raw_path": b"/api/v1/chat",
        "query_string": b"",
        "headers": [(b"content-length", b"99999"), (b"host", b"127.0.0.1")],
        "client": ("127.0.0.1", 5000),
        "server": ("127.0.0.1", 8095),
    }
    messages: list[dict[str, object]] = []

    async def receive() -> dict[str, object]:
        return {"type": "http.request", "body": b"{}", "more_body": False}

    async def send(message: dict[str, object]) -> None:
        messages.append(message)

    asyncio.run(app(scope, receive, send))

    start = next(message for message in messages if message["type"] == "http.response.start")
    assert start["status"] == 400
    raw_headers = start["headers"]
    assert isinstance(raw_headers, list)
    assert any(key.lower() == b"x-correlation-id" for key, _value in raw_headers)
    body = b"".join(
        message["body"] for message in messages if message["type"] == "http.response.body" and isinstance(message.get("body"), bytes)
    )
    payload = json.loads(body)
    assert payload["code"] == "INVALID_REQUEST"
    assert "16 KiB" in payload["message"]
    assert provider.messages is None


def test_success_logs_do_not_contain_the_question(client: TestClient, caplog: pytest.LogCaptureFixture) -> None:
    secret = "acct-should-not-be-logged-9988"
    with caplog.at_level(logging.INFO):
        response = client.post("/api/v1/chat", json={"question": f"What is a wallet? {secret}"})

    assert response.status_code == 200
    for record in caplog.records:
        rendered = " ".join(str(value) for value in record.__dict__.values())
        assert secret not in rendered
