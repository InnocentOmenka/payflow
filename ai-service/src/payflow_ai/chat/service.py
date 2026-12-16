"""Chat application service.

The route stays thin, the way a Spring controller delegates to an application
service. This class owns the system prompt and the mapping from provider
failures to public API errors. It does not log the question: a later caller
might paste an account number into it.
"""

from __future__ import annotations

import logging

from payflow_ai.chat.prompt import SYSTEM_PROMPT
from payflow_ai.errors import ApiError
from payflow_ai.llm.errors import LlmError, to_api_error
from payflow_ai.llm.models import ChatMessage, Completion
from payflow_ai.llm.provider import LlmProvider

logger = logging.getLogger(__name__)

MAX_ANSWER_CHARS = 8_000


class ChatService:
    def __init__(self, provider: LlmProvider) -> None:
        self._provider = provider

    async def answer(self, question: str) -> Completion:
        messages = [
            ChatMessage(role="system", content=SYSTEM_PROMPT),
            ChatMessage(role="user", content=question),
        ]
        try:
            completion = await self._provider.complete(messages)
        except LlmError as exc:
            raise to_api_error(exc) from exc

        content = completion.content.strip()
        if not content or len(content) > MAX_ANSWER_CHARS:
            raise ApiError(
                code="PROVIDER_ERROR",
                message="The assistant could not answer this question.",
                status_code=502,
            )
        logger.info(
            "chat completed",
            extra={
                "event": "chat.completed",
                "model": completion.model,
                "question_chars": len(question),
                "answer_chars": len(content),
                "input_tokens": completion.usage.input_tokens,
                "output_tokens": completion.usage.output_tokens,
                "usage_available": completion.usage.available,
            },
        )
        return completion.model_copy(update={"content": content})
