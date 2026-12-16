import asyncio
import httpx
import pytest
from payflow_ai.llm.errors import ProviderFailure
from payflow_ai.llm.models import ChatMessage, Completion
from payflow_ai.llm.provider import OpenAiCompatibleProvider


def test_openai_stream_reads_incremental_events(settings):
    body = ('data: {"choices":[{"delta":{"content":"Hello "},"finish_reason":null}]}\n\n'
            'data: {"choices":[{"delta":{"content":"world"},"finish_reason":null}]}\n\n'
            'data: {"choices":[{"delta":{},"finish_reason":"stop"}]}\n\n'
            'data: {"choices":[],"usage":{"prompt_tokens":3,"completion_tokens":2,"total_tokens":5}}\n\n'
            'data: [DONE]\n\n')
    async def scenario():
        async with httpx.AsyncClient(transport=httpx.MockTransport(lambda _: httpx.Response(200, text=body))) as client:
            provider = OpenAiCompatibleProvider(settings, client)
            return [item async for item in provider.stream([ChatMessage(role="user", content="hello")])]
    result = asyncio.run(scenario())
    assert result[:2] == ["Hello ", "world"]
    assert isinstance(result[2], Completion)
    assert result[2].usage.total_tokens == 5


def test_openai_stream_rejects_truncation(settings):
    async def scenario():
        body = 'data: {"choices":[{"delta":{"content":"partial"}}]}\n\n'
        async with httpx.AsyncClient(transport=httpx.MockTransport(lambda _: httpx.Response(200, text=body))) as client:
            provider = OpenAiCompatibleProvider(settings, client)
            with pytest.raises(ProviderFailure):
                _ = [item async for item in provider.stream([ChatMessage(role="user", content="hello")])]
    asyncio.run(scenario())
