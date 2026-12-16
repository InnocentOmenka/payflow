"""Authenticated conversation replies with durable replay and idempotency guards."""
import hashlib
import json
from datetime import datetime, timedelta, timezone

from sqlalchemy import DateTime, ForeignKey, String, Text, UniqueConstraint, select
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Mapped, Session, mapped_column

from payflow_ai.chat.prompt import SYSTEM_PROMPT
from payflow_ai.errors import ApiError
from payflow_ai.llm.errors import LlmError, ProviderTimeout
from payflow_ai.llm.models import ChatMessage
from payflow_ai.persistence.conversations import Base, Message, get_conversation
from payflow_ai.security.authorization import Principal


class ReplyRequest(Base):
    __tablename__ = "conversation_reply_requests"
    id: Mapped[str] = mapped_column(String(64), primary_key=True)
    conversation_id: Mapped[str] = mapped_column(ForeignKey("conversations.id", ondelete="CASCADE"), nullable=False)
    delegation_id_hash: Mapped[str] = mapped_column(String(64), nullable=False, unique=True)
    input_hash: Mapped[str] = mapped_column(String(64), nullable=False)
    state: Mapped[str] = mapped_column(String(16), nullable=False)
    response_json: Mapped[str | None] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    __table_args__ = (UniqueConstraint("conversation_id", "id", name="uq_reply_conversation_id"),)


class DelegationUse(Base):
    __tablename__ = "delegation_uses"
    id: Mapped[str] = mapped_column(String(64), primary_key=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)


def _hash(value: str) -> str:
    return hashlib.sha256(value.encode()).hexdigest()


def prepare(session: Session, owner: Principal, conversation_id: str, text: str, request_key: str, max_input_tokens: int):
    if get_conversation(session, owner, conversation_id) is None:
        raise ApiError(code="NOT_FOUND", message="The requested resource does not exist.", status_code=404)
    session.add(DelegationUse(id=_hash(owner.service_id + "\0" + owner.delegation_id), created_at=datetime.now(timezone.utc)))
    try:
        session.commit()
    except IntegrityError:
        session.rollback()
        raise ApiError(code="REQUEST_REPLAYED", message="Request has already been processed.", status_code=409) from None
    # IDs are scoped to the authorized owner and conversation, never caller supplied identity.
    key = _hash(json.dumps([owner.customer_id, owner.tenant_id, conversation_id, request_key], separators=(",", ":")))
    digest = _hash(text)
    existing = session.get(ReplyRequest, key)
    if existing:
        if existing.input_hash != digest:
            raise ApiError(code="IDEMPOTENCY_CONFLICT", message="Request key already used with different content.", status_code=409)
        if existing.state == "completed":
            return key, json.loads(existing.response_json), None
        raise ApiError(code="REQUEST_IN_PROGRESS", message="Request cannot be repeated.", status_code=409)
    # Bind each signed delegation to exactly one operation, permanently within retention.
    record = ReplyRequest(id=key, conversation_id=conversation_id,
                          delegation_id_hash=_hash(owner.service_id + "\0" + owner.delegation_id),
                          input_hash=digest, state="pending", created_at=datetime.now(timezone.utc))
    session.add(record)
    try:
        session.commit()
    except IntegrityError:
        session.rollback()
        raise ApiError(code="REQUEST_REPLAYED", message="Request has already been processed.", status_code=409) from None
    rows = list(session.scalars(select(Message).where(Message.conversation_id == conversation_id)
                                .order_by(Message.created_at.desc(), Message.id.desc()).limit(100)))
    # UTF-8 bytes are an intentionally conservative proxy, not a model tokenizer.
    budget = max_input_tokens - len(SYSTEM_PROMPT.encode()) - len(text.encode()) - 32
    if budget < 0:
        record.state = "failed"
        session.commit()
        raise ApiError(code="CONTEXT_BUDGET_EXCEEDED", message="Message exceeds the configured context budget.", status_code=400)
    selected = []
    for row in rows:
        if row.role not in {"user", "assistant"}:
            continue
        size = len(row.content.encode()) + 16
        if size > budget:
            break
        budget -= size
        selected.append(ChatMessage(role=row.role, content=row.content))
    return key, None, [ChatMessage(role="system", content=SYSTEM_PROMPT), *reversed(selected), ChatMessage(role="user", content=text)]


async def generate(session: Session, owner: Principal, conversation_id: str, text: str, key: str, messages: list[ChatMessage], provider):
    record = session.get(ReplyRequest, key)
    try:
        # No customer text is sent to external providers until a trustworthy data-minimization gateway exists.
        if getattr(provider, "customer_data_safe", False) is not True:
            raise ApiError(code="CUSTOMER_PROVIDER_DISABLED", message="Customer data processing is not configured.", status_code=503)
        result = await provider.complete(messages)
        return persist_completion(session, owner, conversation_id, text, key, result)
    except BaseException as exc:
        fail_request(session, key)
        if isinstance(exc, ProviderTimeout):
            raise ApiError(code="PROVIDER_TIMEOUT", message="The assistant did not respond in time.", status_code=504) from exc
        if isinstance(exc, LlmError):
            raise ApiError(code="PROVIDER_ERROR", message="The assistant could not answer this question.", status_code=502) from exc
        raise


def persist_completion(session, owner, conversation_id, text, key, result):
        record = session.get(ReplyRequest, key)
        content = result.content.strip()
        if not content or len(content) > 8000:
            raise ApiError(code="PROVIDER_ERROR", message="The assistant could not answer this question.", status_code=502)
        if get_conversation(session, owner, conversation_id) is None:
            raise ApiError(code="NOT_FOUND", message="The requested resource does not exist.", status_code=404)
        now = datetime.now(timezone.utc)
        session.add_all([Message(conversation_id=conversation_id, role="user", content=text, created_at=now),
                         Message(conversation_id=conversation_id, role="assistant", content=content, created_at=now + timedelta(microseconds=1))])
        body = {"answer": content, "model": result.model, "usage": result.usage.model_dump()}
        record.state = "completed"
        record.response_json = json.dumps(body)
        session.commit()
        return body


def fail_request(session, key):
    session.rollback()
    record = session.get(ReplyRequest, key)
    if record is not None and record.state == "pending":
        record.state = "failed"
        session.commit()
