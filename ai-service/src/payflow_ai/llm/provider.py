"""OpenAI-compatible chat provider.

The Java wallet talks to Paystack through a `PaystackProvider` interface and
swaps in `FakePaystack` during tests. `LlmProvider` is that same seam.
`OpenAiCompatibleProvider` is the HTTP adapter. Tests pass a fake provider or
an `httpx.MockTransport`; neither path opens a socket to Groq.

`httpx` is the HTTP client, equivalent to Spring's `RestClient`. The official
OpenAI SDK is intentionally not a dependency yet: one small adapter is enough
until a second provider needs it.
"""

from __future__ import annotations

import logging
import time
import json
from typing import Protocol

import httpx

from payflow_ai.config import Settings
from payflow_ai.llm.errors import ProviderFailure, ProviderNotConfigured, ProviderTimeout, ProviderUnavailable
from payflow_ai.llm.models import ChatMessage, Completion, ModelStep, TokenUsage
from payflow_ai.llm.parsing import parse_completion, parse_tool_step, _usage

logger = logging.getLogger(__name__)

_UNAVAILABLE_STATUS = {408, 425, 429}


class LlmProvider(Protocol):
    async def complete(self, messages: list[ChatMessage]) -> Completion:
        """Return one completion for an already constructed message list."""


def build_http_client(settings: Settings) -> httpx.AsyncClient:
    """Build the process-wide client.

    `trust_env=False` ignores `HTTP_PROXY` and similar variables so the API key
    cannot be redirected by the ambient shell. Redirects are disabled for the
    same reason: a 302 would replay `Authorization` to another host.
    """
    timeout = httpx.Timeout(settings.llm_timeout_seconds)
    return httpx.AsyncClient(
        timeout=timeout,
        follow_redirects=False,
        trust_env=False,
        limits=httpx.Limits(max_connections=20, max_keepalive_connections=5),
        headers={"User-Agent": "payflow-ai/0.1.0"},
    )


class OpenAiCompatibleProvider:
    def __init__(self, settings: Settings, client: httpx.AsyncClient) -> None:
        self._settings = settings
        self._client = client
        self._url = f"{str(settings.llm_base_url).rstrip('/')}/chat/completions"

    async def stream(self, messages: list[ChatMessage]):
        """Consume incremental OpenAI-compatible SSE; never enabled for customer data."""
        key = self._settings.llm_api_key.get_secret_value().strip()
        if not key:
            raise ProviderNotConfigured("LLM API key is empty.")
        payload = {"model": self._settings.llm_model, "messages": [m.model_dump() for m in messages],
                   "temperature": self._settings.llm_temperature, "max_tokens": self._settings.llm_max_output_tokens,
                   "stream": True, "stream_options": {"include_usage": True}}
        chunks = []
        usage = TokenUsage()
        model = self._settings.llm_model
        finished = False
        saw_done = False
        try:
            async with self._client.stream("POST", self._url, json=payload, headers={"Authorization": f"Bearer {key}"}) as response:
                if response.status_code in _UNAVAILABLE_STATUS or response.status_code >= 500:
                    raise ProviderUnavailable("Provider unavailable.")
                if response.status_code != 200:
                    raise ProviderFailure("Provider rejected request.")
                async for line in response.aiter_lines():
                    if not line.startswith("data:"):
                        continue
                    data = line[5:].strip()
                    if data == "[DONE]":
                        saw_done = True
                        break
                    try:
                        item = json.loads(data)
                        if not isinstance(item, dict):
                            raise ValueError
                        model = item.get("model") or model
                        if item.get("usage") is not None:
                            usage = _usage(item["usage"])
                        choices = item.get("choices", [])
                        for choice in choices:
                            finish = choice.get("finish_reason")
                            if finish is not None:
                                if finish != "stop":
                                    raise ProviderFailure("Incomplete provider stream.")
                                finished = True
                            content = choice.get("delta", {}).get("content")
                            if content:
                                if not isinstance(content, str) or sum(map(len, chunks)) + len(content) > 8000:
                                    raise ProviderFailure("Invalid provider stream.")
                                chunks.append(content)
                                yield content
                    except (ValueError, TypeError, AttributeError, KeyError) as exc:
                        raise ProviderFailure("Invalid provider stream.") from exc
        except httpx.TimeoutException as exc:
            raise ProviderTimeout("Provider timed out.") from exc
        except httpx.HTTPError as exc:
            raise ProviderUnavailable("Provider unavailable.") from exc
        if not saw_done or not finished or not chunks:
            raise ProviderFailure("Incomplete provider stream.")
        yield Completion(content="".join(chunks), model=model, usage=usage)

    async def complete(self, messages: list[ChatMessage]) -> Completion:
        payload = {"messages": [message.model_dump() for message in messages]}
        body, status, elapsed_ms = await self._post(payload)
        completion = parse_completion(body, self._settings.llm_model)
        self._log_completed(completion.model, completion.usage, elapsed_ms, status)
        return completion

    async def complete_with_tools(self, messages: list[dict], tools: list[dict] | None) -> ModelStep:
        """One tool-calling round. `messages` are already in OpenAI wire format.

        With `tools=None` the model cannot request a tool and must answer in text.
        """
        payload: dict = {"messages": messages}
        if tools:
            payload["tools"] = tools
            payload["tool_choice"] = "auto"
        body, status, elapsed_ms = await self._post(payload)
        step = parse_tool_step(body, self._settings.llm_model)
        self._log_completed(step.model, step.usage, elapsed_ms, status)
        return step

    async def _post(self, payload: dict) -> tuple[object, int, float]:
        """Send one chat-completions request and map transport failures to provider errors."""
        key = self._settings.llm_api_key.get_secret_value().strip()
        if not key:
            raise ProviderNotConfigured("LLM API key is empty.")
        payload = {
            "model": self._settings.llm_model,
            "temperature": self._settings.llm_temperature,
            "max_tokens": self._settings.llm_max_output_tokens,
            **payload,
        }
        started = time.perf_counter()
        try:
            response = await self._client.post(
                self._url,
                json=payload,
                headers={"Authorization": f"Bearer {key}"},
            )
        except httpx.TimeoutException as exc:
            self._log_failure(exc, started, None)
            raise ProviderTimeout("The LLM provider timed out.") from exc
        except httpx.HTTPError as exc:
            self._log_failure(exc, started, None)
            raise ProviderUnavailable("The LLM provider could not be reached.") from exc

        elapsed_ms = _elapsed_ms(started)
        status = response.status_code
        if status in _UNAVAILABLE_STATUS or status >= 500:
            self._log_status(status, elapsed_ms)
            raise ProviderUnavailable(f"The LLM provider returned HTTP {status}.")
        if status != 200:
            self._log_status(status, elapsed_ms)
            raise ProviderFailure(f"The LLM provider returned HTTP {status}.")
        try:
            return response.json(), status, elapsed_ms
        except ValueError as exc:
            self._log_status(status, elapsed_ms)
            raise ProviderFailure("The LLM provider returned invalid JSON.") from exc

    def _log_completed(self, model: str, usage: TokenUsage, elapsed_ms: float, status: int) -> None:
        logger.info(
            "llm completion received",
            extra={
                "event": "llm.completed",
                "model": model,
                "latency_ms": elapsed_ms,
                "input_tokens": usage.input_tokens,
                "output_tokens": usage.output_tokens,
                "total_tokens": usage.total_tokens,
                "usage_available": usage.available,
                "status_code": status,
            },
        )

    def _log_failure(self, exc: Exception, started: float, status_code: int | None) -> None:
        logger.warning(
            "llm request failed",
            extra={
                "event": "llm.failed",
                "error_type": type(exc).__name__,
                "latency_ms": _elapsed_ms(started),
                "status_code": status_code,
            },
        )

    def _log_status(self, status_code: int, elapsed_ms: float) -> None:
        logger.warning(
            "llm request rejected",
            extra={
                "event": "llm.rejected",
                "error_type": "HTTPStatusError",
                "latency_ms": elapsed_ms,
                "status_code": status_code,
            },
        )


def _elapsed_ms(started: float) -> float:
    return round((time.perf_counter() - started) * 1000, 1)
