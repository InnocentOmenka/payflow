"""Remove expired or deleted conversation content in bounded transactions."""
import asyncio
import logging
from datetime import datetime, timedelta, timezone

from sqlalchemy import delete, or_, select
from sqlalchemy.orm import Session

from payflow_ai.persistence.conversations import Conversation, Message
from payflow_ai.persistence.replies import DelegationUse, ReplyRequest
from payflow_ai.documents.models import Document, DocumentChunk

logger = logging.getLogger(__name__)


def cleanup_batch(session: Session, limit: int = 100) -> int:
    if limit < 1 or limit > 1000:
        raise ValueError("Cleanup batch size must be between 1 and 1000")
    ids = list(session.scalars(select(Conversation.id).where(or_(
        Conversation.deleted_at.is_not(None),
        Conversation.expires_at <= datetime.now(timezone.utc),
    )).order_by(Conversation.id).limit(limit).with_for_update(skip_locked=True)))
    if ids:
        session.execute(delete(Message).where(Message.conversation_id.in_(ids)))
        session.execute(delete(ReplyRequest).where(ReplyRequest.conversation_id.in_(ids)))
        session.execute(delete(Conversation).where(Conversation.id.in_(ids)))
    session.execute(delete(DelegationUse).where(DelegationUse.created_at < datetime.now(timezone.utc) - timedelta(days=90)))
    document_ids = list(session.scalars(select(Document.id).where(or_(Document.deleted_at.is_not(None), Document.expires_at <= datetime.now(timezone.utc))).order_by(Document.id).limit(limit).with_for_update(skip_locked=True)))
    if document_ids:
        session.execute(delete(DocumentChunk).where(DocumentChunk.document_id.in_(document_ids)))
        session.execute(delete(Document).where(Document.id.in_(document_ids)))
    return len(ids) + len(document_ids)


def cleanup_once(engine) -> int:
    with Session(engine) as session, session.begin():
        return cleanup_batch(session)


async def run_cleanup(engine, interval_seconds: int) -> None:
    while True:
        try:
            count = await asyncio.to_thread(cleanup_once, engine)
            logger.info("retention cleanup completed", extra={"event": "retention.cleanup", "removed_count": count})
        except Exception as exc:
            logger.error("retention cleanup failed", extra={"event": "retention.failed", "error_type": type(exc).__name__})
        await asyncio.sleep(interval_seconds)
