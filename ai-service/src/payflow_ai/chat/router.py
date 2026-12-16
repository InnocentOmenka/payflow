"""Chat HTTP route. Local and private-network use only."""

from __future__ import annotations

from fastapi import APIRouter, Depends

from payflow_ai.chat.schemas import ChatRequest, ChatResponse, UsageResponse
from payflow_ai.chat.service import ChatService
from payflow_ai.correlation import current_correlation_id
from payflow_ai.dependencies import get_chat_service
from payflow_ai.errors import ErrorResponse

router = APIRouter(prefix="/chat", tags=["chat"])


@router.post(
    "",
    response_model=ChatResponse,
    responses={
        400: {"model": ErrorResponse},
        502: {"model": ErrorResponse},
        503: {"model": ErrorResponse},
        504: {"model": ErrorResponse},
    },
)
async def chat(body: ChatRequest, service: ChatService = Depends(get_chat_service)) -> ChatResponse:
    completion = await service.answer(body.question)
    return ChatResponse(
        answer=completion.content,
        model=completion.model,
        usage=UsageResponse(
            input_tokens=completion.usage.input_tokens,
            output_tokens=completion.usage.output_tokens,
            total_tokens=completion.usage.total_tokens,
            available=completion.usage.available,
        ),
        correlation_id=current_correlation_id(),
    )
