from __future__ import annotations

import asyncio
import json

import httpx
import pytest

from payflow_ai.config import Settings
from payflow_ai.llm.errors import ProviderFailure, ProviderNotConfigured, ProviderTimeout, ProviderUnavailable
from payflow_ai.llm.models import ChatMessage
from payflow_ai.llm.parsing import parse_completion
from payflow_ai.llm.provider import OpenAiCompatibleProvider, build_http_client
from payflow_ai.main import create_app
from fastapi.testclient import TestClient


def _message() -> list[ChatMessage]:
    return [ChatMessage(role="user", content="How do wallets work?")]


def _settings(**overrides: object) -> Settings:
    values: dict[str, object] = {
        "_env_file": None,
        "environment": "test",
        "llm_base_url": "https://llm.invalid/v1",
        "llm_model": "test-model",
        "llm_api_key": "sk-test-should-not-leak",
        "llm_timeout_seconds": 5,
        "llm_max_output_tokens": 128,
        "llm_temperature": 0,
    }
    values.update(overrides)
    return Settings(**values)  # type: ignore[arg-type]


def test_http_client_disables_proxy_redirects_and_sets_timeout(settings: Settings) -> None:
    client = build_http_client(settings)
    try:
        assert client.timeout is not None
        assert client.timeout.read == settings.llm_timeout_seconds
        assert client.follow_redirects is False
        assert client.trust_env is False
    finally:
        asyncio.run(client.aclose())


def test_mocked_completion_extracts_token_usage(settings: Settings) -> None:
    captured: dict[str, object] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        captured["authorization"] = request.headers["authorization"]
        captured["body"] = json.loads(request.content.decode())
        captured["url"] = str(request.url)
        return httpx.Response(
            200,
            json={
                "model": "test-model",
                "choices": [{"message": {"role": "assistant", "content": "A wallet holds value."}}],
                "usage": {"prompt_tokens": 24, "completion_tokens": 377, "total_tokens": 401},
            },
        )

    async def scenario() -> None:
        transport = httpx.MockTransport(handler)
        async with httpx.AsyncClient(transport=transport) as client:
            provider = OpenAiCompatibleProvider(settings, client)
            completion = await provider.complete(_message())
        assert completion.content == "A wallet holds value."
        assert completion.model == "test-model"
        assert completion.usage.input_tokens == 24
        assert completion.usage.output_tokens == 377
        assert completion.usage.total_tokens == 401
        assert completion.usage.available is True

    asyncio.run(scenario())
    assert captured["authorization"] == "Bearer test-key"
    assert captured["url"] == "https://llm.invalid/v1/chat/completions"
    body = captured["body"]
    assert isinstance(body, dict)
    assert body["model"] == "test-model"
    assert body["max_tokens"] == 128
    assert "sk-test-should-not-leak" not in json.dumps(body)


def test_missing_usage_is_marked_unavailable() -> None:
    completion = parse_completion(
        {"model": "test-model", "choices": [{"message": {"content": "Hello"}}]},
        "fallback-model",
    )

    assert completion.usage.available is False
    assert completion.usage.input_tokens == 0
    assert completion.usage.output_tokens == 0
    assert completion.usage.total_tokens == 0


def test_input_output_aliases_and_reported_total_are_preserved() -> None:
    completion = parse_completion(
        {
            "choices": [{"message": {"content": "Hello"}}],
            "usage": {"input_tokens": 3, "output_tokens": 4, "total_tokens": 10},
        },
        "fallback-model",
    )

    assert completion.model == "fallback-model"
    assert completion.usage.available is True
    assert completion.usage.input_tokens == 3
    assert completion.usage.output_tokens == 4
    assert completion.usage.total_tokens == 10


def test_text_parts_are_joined() -> None:
    completion = parse_completion(
        {
            "model": "test-model",
            "choices": [{"message": {"content": [{"type": "text", "text": "Hello "}, {"type": "text", "text": "there"}]}}],
        },
        "test-model",
    )

    assert completion.content == "Hello there"


def test_non_integer_usage_is_rejected() -> None:
    with pytest.raises(ProviderFailure):
        parse_completion(
            {"choices": [{"message": {"content": "Hi"}}], "usage": {"prompt_tokens": True}},
            "test-model",
        )


def test_negative_usage_is_rejected() -> None:
    with pytest.raises(ProviderFailure):
        parse_completion(
            {"choices": [{"message": {"content": "Hi"}}], "usage": {"prompt_tokens": -1}},
            "test-model",
        )


def test_timeout_does_not_include_provider_body() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("timed out talking to secret-host", request=request)

    async def scenario() -> None:
        transport = httpx.MockTransport(handler)
        async with httpx.AsyncClient(transport=transport, timeout=5.0) as client:
            provider = OpenAiCompatibleProvider(_settings(), client)
            with pytest.raises(ProviderTimeout) as caught:
                await provider.complete(_message())
        assert "secret-host" not in str(caught.value)

    asyncio.run(scenario())


def test_connection_failure_and_upstream_status(settings: Settings) -> None:
    def unavailable(request: httpx.Request) -> httpx.Response:
        return httpx.Response(503, text="upstream-secret-body")

    def rejected(request: httpx.Request) -> httpx.Response:
        return httpx.Response(401, text="bad-key-body")

    def offline(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("connection refused", request=request)

    async def expect(handler: httpx.MockTransport | object, error: type[Exception]) -> None:
        transport = handler if isinstance(handler, httpx.MockTransport) else httpx.MockTransport(handler)  # type: ignore[arg-type]
        async with httpx.AsyncClient(transport=transport, timeout=5.0) as client:
            provider = OpenAiCompatibleProvider(settings, client)
            with pytest.raises(error) as caught:
                await provider.complete(_message())
        assert "upstream-secret-body" not in str(caught.value)
        assert "bad-key-body" not in str(caught.value)

    asyncio.run(expect(unavailable, ProviderUnavailable))
    asyncio.run(expect(rejected, ProviderFailure))
    asyncio.run(expect(offline, ProviderUnavailable))


def test_empty_key_does_not_call_the_network() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        raise AssertionError("network call")

    async def scenario() -> None:
        transport = httpx.MockTransport(handler)
        async with httpx.AsyncClient(transport=transport) as client:
            provider = OpenAiCompatibleProvider(_settings(llm_api_key=""), client)
            with pytest.raises(ProviderNotConfigured):
                await provider.complete(_message())

    asyncio.run(scenario())


def test_unconfigured_chat_returns_503_without_calling_provider() -> None:
    settings = _settings(llm_api_key="")

    def handler(request: httpx.Request) -> httpx.Response:
        raise AssertionError("network call")

    transport = httpx.MockTransport(handler)
    client = httpx.AsyncClient(transport=transport)
    try:
        provider = OpenAiCompatibleProvider(settings, client)
        app = create_app(settings, provider)
        with TestClient(app) as test_client:
            response = test_client.post("/api/v1/chat", json={"question": "Hello"})
        assert response.status_code == 503
        assert response.json()["code"] == "LLM_NOT_CONFIGURED"
    finally:
        asyncio.run(client.aclose())
