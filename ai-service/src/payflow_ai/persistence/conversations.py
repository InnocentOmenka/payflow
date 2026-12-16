"""Conversation storage primitives. Callers supply verified principals only."""
from datetime import datetime, timedelta, timezone
from uuid import uuid4

from sqlalchemy import DateTime, ForeignKey, Index, String, Text, select
from sqlalchemy.orm import DeclarativeBase, Mapped, Session, mapped_column, relationship

from payflow_ai.security.authorization import Principal


class Base(DeclarativeBase):
    pass


class Conversation(Base):
    __tablename__ = "conversations"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid4()))
    customer_id: Mapped[str] = mapped_column(String(255), nullable=False)
    tenant_id: Mapped[str | None] = mapped_column(String(255), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True))
    messages: Mapped[list["Message"]] = relationship(cascade="all, delete-orphan", passive_deletes=True)
    __table_args__ = (Index("ix_conversation_owner", "customer_id", "tenant_id", "id"),)


class Message(Base):
    __tablename__ = "conversation_messages"
    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=lambda: str(uuid4()))
    conversation_id: Mapped[str] = mapped_column(ForeignKey("conversations.id", ondelete="CASCADE"), nullable=False, index=True)
    role: Mapped[str] = mapped_column(String(16), nullable=False)
    content: Mapped[str] = mapped_column(Text, nullable=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), nullable=False)


def create_conversation(session: Session, owner: Principal, retention_days: int = 90) -> Conversation:
    if retention_days <= 0:
        raise ValueError("retention_days must be positive")
    now = datetime.now(timezone.utc)
    item = Conversation(customer_id=owner.customer_id, tenant_id=owner.tenant_id, created_at=now,
                        expires_at=now + timedelta(days=retention_days))
    session.add(item)
    session.flush()
    return item


def get_conversation(session: Session, owner: Principal, conversation_id: str) -> Conversation | None:
    return session.scalar(select(Conversation).where(
        Conversation.id == conversation_id, Conversation.customer_id == owner.customer_id,
        Conversation.tenant_id == owner.tenant_id, Conversation.deleted_at.is_(None),
        Conversation.expires_at > datetime.now(timezone.utc)))


def delete_conversation(session: Session, owner: Principal, conversation_id: str) -> bool:
    item = get_conversation(session, owner, conversation_id)
    if item is None:
        return False
    item.deleted_at = datetime.now(timezone.utc)
    session.flush()
    return True
