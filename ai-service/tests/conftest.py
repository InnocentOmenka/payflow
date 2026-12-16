from __future__ import annotations

import os

import pytest
from fastapi.testclient import TestClient

from payflow_ai.config import Settings
from payflow_ai.main import create_app
from tests.fakes import ScriptedProvider


@pytest.fixture(autouse=True)
def clear_service_env(monkeypatch: pytest.MonkeyPatch) -> None:
    """Keep tests independent from a developer shell or a local .env file."""
    for key in list(os.environ):
        if key.upper().startswith("PAYFLOW_AI_") or key.upper() == "GROQ_API_KEY":
            monkeypatch.delenv(key, raising=False)


@pytest.fixture
def settings() -> Settings:
    return Settings(
        _env_file=None,
        environment="test",
        host="127.0.0.1",
        port=8095,
        log_level="INFO",
        llm_base_url="https://llm.invalid/v1",
        llm_model="test-model",
        llm_api_key="test-key",
        llm_timeout_seconds=5,
        llm_max_output_tokens=128,
        llm_temperature=0,
    )


@pytest.fixture
def provider() -> ScriptedProvider:
    return ScriptedProvider()


@pytest.fixture
def client(settings: Settings, provider: ScriptedProvider) -> TestClient:
    app = create_app(settings, provider)
    with TestClient(app) as test_client:
        yield test_client
