"""Request-scoped dependencies.

FastAPI's `Depends` is the small equivalent of a Spring method parameter
annotated for injection. The provider itself is stored on the application,
which is the process-wide singleton.
"""

from __future__ import annotations

from fastapi import Request

from payflow_ai.chat.service import ChatService
from payflow_ai.config import Settings
from payflow_ai.errors import ApiError
from payflow_ai.llm.provider import LlmProvider


def get_settings(request: Request) -> Settings:
    return request.app.state.settings


def get_provider(request: Request) -> LlmProvider:
    provider = getattr(request.app.state, "provider", None)
    if provider is None:
        raise ApiError(
            code="LLM_NOT_CONFIGURED",
            message="The assistant is not configured.",
            status_code=503,
        )
    return provider


def get_chat_service(request: Request) -> ChatService:
    return ChatService(get_provider(request))
