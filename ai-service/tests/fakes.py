"""In-memory provider used by API tests. No socket is opened."""

from __future__ import annotations

from payflow_ai.llm.models import ChatMessage, Completion, TokenUsage


def sample_completion() -> Completion:
    return Completion(
        content="A PayFlow wallet holds value you can transfer. I cannot see any account.",
        model="test-model",
        usage=TokenUsage(input_tokens=11, output_tokens=4, total_tokens=15, available=True),
    )


class ScriptedProvider:
    customer_data_safe = True
    def __init__(self, result: Completion | None = None, error: BaseException | None = None) -> None:
        self.result = result if result is not None else sample_completion()
        self.error = error
        self.messages: list[ChatMessage] | None = None

    async def complete(self, messages: list[ChatMessage]) -> Completion:
        self.messages = list(messages)
        if self.error is not None:
            raise self.error
        return self.result

    async def stream(self, messages: list[ChatMessage]):
        self.messages = list(messages)
        if self.error is not None:
            raise self.error
        midpoint = len(self.result.content) // 2
        yield self.result.content[:midpoint]
        yield self.result.content[midpoint:]
        yield self.result
