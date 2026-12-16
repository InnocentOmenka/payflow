from __future__ import annotations

import pytest
from pydantic import SecretStr, ValidationError

from payflow_ai.config import DEFAULT_BASE_URL, DEFAULT_MODEL, Settings


def test_defaults_are_local_and_loopback() -> None:
    settings = Settings(_env_file=None)

    assert settings.environment == "local"
    assert settings.host == "127.0.0.1"
    assert settings.port == 8095
    assert settings.llm_model == DEFAULT_MODEL
    assert str(settings.llm_base_url).rstrip("/") == DEFAULT_BASE_URL
    assert settings.llm_timeout_seconds == 20
    assert settings.llm_api_key.get_secret_value() == ""
    assert settings.docs_enabled is True
    assert settings.loopback_only is True


def test_environment_overrides_model_and_timeout(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("PAYFLOW_AI_LLM_MODEL", "openai/gpt-oss-120b")
    monkeypatch.setenv("PAYFLOW_AI_LLM_TIMEOUT_SECONDS", "9")
    monkeypatch.setenv("PAYFLOW_AI_HOST", "localhost")

    settings = Settings(_env_file=None)

    assert settings.llm_model == "openai/gpt-oss-120b"
    assert settings.llm_timeout_seconds == 9
    assert settings.host == "localhost"


def test_service_key_wins_over_groq_key(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("GROQ_API_KEY", "from-groq")
    monkeypatch.setenv("PAYFLOW_AI_LLM_API_KEY", "from-service")

    settings = Settings(_env_file=None)

    assert settings.llm_api_key.get_secret_value() == "from-service"


def test_groq_api_key_is_accepted(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("GROQ_API_KEY", "from-groq")

    settings = Settings(_env_file=None)

    assert settings.llm_api_key.get_secret_value() == "from-groq"


def test_api_key_is_redacted() -> None:
    settings = Settings(_env_file=None, llm_api_key="super-secret-key")

    assert isinstance(settings.llm_api_key, SecretStr)
    assert "super-secret-key" not in repr(settings)
    assert "super-secret-key" not in settings.model_dump_json()
    assert settings.model_dump()["llm_api_key"] == "**********"


def test_rejects_blank_model() -> None:
    with pytest.raises(ValidationError):
        Settings(_env_file=None, llm_model="  ")


def test_rejects_non_positive_timeout() -> None:
    with pytest.raises(ValidationError):
        Settings(_env_file=None, llm_timeout_seconds=0)


def test_rejects_unsupported_log_level() -> None:
    with pytest.raises(ValidationError):
        Settings(_env_file=None, log_level="verbose")


def test_rejects_credentials_in_provider_url() -> None:
    with pytest.raises(ValidationError):
        Settings(_env_file=None, llm_base_url="https://user:secret@llm.invalid/v1")


def test_production_requires_https() -> None:
    with pytest.raises(ValidationError):
        Settings(
            _env_file=None,
            environment="production",
            llm_base_url="http://llm.invalid/v1",
        )


def test_docs_are_hidden_outside_local_environments() -> None:
    settings = Settings(
        _env_file=None,
        environment="production",
        llm_base_url="https://llm.invalid/v1",
        llm_api_key="present",
    )

    assert settings.docs_enabled is False
