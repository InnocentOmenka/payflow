"""Private, delegated conversation lifecycle API."""
from datetime import datetime, timezone
from typing import Generator
import json

from fastapi import APIRouter, Depends, Request, Header
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator
from sqlalchemy import select
from sqlalchemy.orm import Session

from payflow_ai.errors import ApiError
from payflow_ai.persistence.conversations import Conversation, Message, create_conversation, delete_conversation, get_conversation
from payflow_ai.security.authorization import Principal
from payflow_ai.security.dependencies import require_scope
from payflow_ai.dependencies import get_provider
from payflow_ai.persistence.replies import prepare, generate, persist_completion, fail_request
from payflow_ai.llm.models import Completion

router = APIRouter(prefix="/conversations", tags=["conversations"])


class ConversationResponse(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: str
    created_at: datetime
    expires_at: datetime


class MessageRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    content: str = Field(min_length=1, max_length=2000)

    @field_validator("content")
    @classmethod
    def validate_content(cls, value: str) -> str:
        value = value.strip()
        if not value or "\x00" in value:
            raise ValueError("Message must not be blank or contain NUL.")
        return value


class MessageResponse(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: str
    role: str
    content: str
    created_at: datetime


def get_session(request: Request) -> Generator[Session, None, None]:
    engine = getattr(request.app.state, "database_engine", None)
    if engine is None:
        raise ApiError(code="DATABASE_NOT_CONFIGURED", message="Conversation storage is not configured.", status_code=503)
    with Session(engine) as session:
        yield session


@router.post("", status_code=201, response_model=ConversationResponse)
def create(owner: Principal = Depends(require_scope("ai:conversation:write")), session: Session = Depends(get_session)):
    item = create_conversation(session, owner)
    session.commit()
    session.refresh(item)
    return item


@router.get("/{conversation_id}", response_model=ConversationResponse)
def read(conversation_id: str, owner: Principal = Depends(require_scope("ai:conversation:read")), session: Session = Depends(get_session)):
    item = get_conversation(session, owner, conversation_id)
    if item is None:
        raise ApiError(code="NOT_FOUND", message="The requested resource does not exist.", status_code=404)
    return item


@router.delete("/{conversation_id}", status_code=204)
def delete(conversation_id: str, owner: Principal = Depends(require_scope("ai:conversation:delete")), session: Session = Depends(get_session)):
    if not delete_conversation(session, owner, conversation_id):
        raise ApiError(code="NOT_FOUND", message="The requested resource does not exist.", status_code=404)
    session.commit()


@router.post("/{conversation_id}/messages", status_code=201, response_model=MessageResponse)
def append_message(conversation_id: str, body: MessageRequest, owner: Principal = Depends(require_scope("ai:conversation:write")), session: Session = Depends(get_session)):
    if get_conversation(session, owner, conversation_id) is None:
        raise ApiError(code="NOT_FOUND", message="The requested resource does not exist.", status_code=404)
    message = Message(conversation_id=conversation_id, role="user", content=body.content, created_at=datetime.now(timezone.utc))
    session.add(message)
    session.commit()
    session.refresh(message)
    return message


@router.get("/{conversation_id}/messages", response_model=list[MessageResponse])
def list_messages(conversation_id: str, owner: Principal = Depends(require_scope("ai:conversation:read")), session: Session = Depends(get_session)):
    if get_conversation(session, owner, conversation_id) is None:
        raise ApiError(code="NOT_FOUND", message="The requested resource does not exist.", status_code=404)
    return list(session.scalars(select(Message).join(Conversation).where(
        Conversation.id == conversation_id, Conversation.customer_id == owner.customer_id,
        Conversation.tenant_id == owner.tenant_id, Conversation.deleted_at.is_(None),
        Conversation.expires_at > datetime.now(timezone.utc),
    ).order_by(Message.created_at, Message.id).limit(100)))


async def reply_impl(conversation_id: str, body: MessageRequest, request: Request, request_key: str,
                     owner: Principal, session: Session, provider):
    if owner.operation != "conversation:reply" or "ai:conversation:write" not in owner.scopes:
        raise ApiError(code="UNAUTHENTICATED", message="Authentication failed.", status_code=401)
    if not request_key or len(request_key) > 128 or not request_key.isascii() or not request_key.isprintable():
        raise ApiError(code="INVALID_REQUEST", message="A valid idempotency key is required.", status_code=400)
    key, cached, messages = prepare(session, owner, conversation_id, body.content, request_key,
                                    request.app.state.settings.conversation_input_budget)
    if cached is not None:
        return cached
    return await generate(session, owner, conversation_id, body.content, key, messages, provider)


@router.post("/{conversation_id}/reply")
async def reply(conversation_id: str, body: MessageRequest, request: Request,
                idempotency_key: str = Header(alias="Idempotency-Key", default=""),
                owner: Principal = Depends(require_scope("ai:chat")), session: Session = Depends(get_session),
                provider=Depends(get_provider)):
    return await reply_impl(conversation_id, body, request, idempotency_key, owner, session, provider)


@router.post("/{conversation_id}/reply/stream")
async def reply_stream(conversation_id: str, body: MessageRequest, request: Request,
                       idempotency_key: str = Header(alias="Idempotency-Key", default=""),
                       owner: Principal = Depends(require_scope("ai:chat")), session: Session = Depends(get_session),
                       provider=Depends(get_provider)):
    if owner.operation != "conversation:reply" or "ai:conversation:write" not in owner.scopes:
        raise ApiError(code="UNAUTHENTICATED", message="Authentication failed.", status_code=401)
    if not idempotency_key or len(idempotency_key) > 128 or not idempotency_key.isascii() or not idempotency_key.isprintable():
        raise ApiError(code="INVALID_REQUEST", message="A valid idempotency key is required.", status_code=400)
    if getattr(provider, "customer_data_safe", False) is not True or not callable(getattr(provider, "stream", None)):
        raise ApiError(code="CUSTOMER_PROVIDER_DISABLED", message="Customer data processing is not configured.", status_code=503)
    key, cached, messages = prepare(session, owner, conversation_id, body.content, idempotency_key,
                                    request.app.state.settings.conversation_input_budget)
    async def events():
        def event(name, payload):
            return f"event: {name}\ndata: {json.dumps(payload)}\n\n"
        if cached is not None:
            yield event("start", {"conversation_id": conversation_id, "request_id": owner.request_id})
            yield event("delta", {"text": cached["answer"]})
            yield event("usage", cached["usage"])
            yield event("done", {"model": cached["model"]})
            return
        chunks = []
        completed = False
        try:
            yield event("start", {"conversation_id": conversation_id, "request_id": owner.request_id})
            async for item in provider.stream(messages):
                if isinstance(item, str):
                    chunks.append(item)
                    if sum(map(len, chunks)) > 8000:
                        raise ValueError("Response too long")
                    yield event("delta", {"text": item})
                elif isinstance(item, Completion):
                    if item.content != "".join(chunks):
                        raise ValueError("Incomplete stream")
                    result = persist_completion(session, owner, conversation_id, body.content, key, item)
                    completed = True
                    yield event("usage", result["usage"])
                    yield event("done", {"model": result["model"]})
                    return
                else:
                    raise ValueError("Invalid stream item")
            raise ValueError("Incomplete stream")
        except Exception:
            fail_request(session, key)
            yield event("error", {"code": "PROVIDER_ERROR", "correlation_id": owner.request_id})
        finally:
            if not completed:
                fail_request(session, key)
    return StreamingResponse(events(), media_type="text/event-stream", headers={"Cache-Control": "no-store"})
