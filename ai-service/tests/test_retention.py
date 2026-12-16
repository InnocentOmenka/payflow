from datetime import datetime, timedelta, timezone
from sqlalchemy import create_engine, select
from sqlalchemy.orm import Session
from payflow_ai.persistence.conversations import Base, Conversation, Message
from payflow_ai.persistence.retention import cleanup_batch


def test_cleanup_removes_expired_and_deleted_messages_only():
    engine = create_engine("sqlite://")
    Base.metadata.create_all(engine)
    now = datetime.now(timezone.utc)
    with Session(engine) as session:
        for name, expires, deleted in [("expired", now - timedelta(days=1), None), ("deleted", now + timedelta(days=1), now), ("active", now + timedelta(days=1), None)]:
            session.add(Conversation(id=name, customer_id="owner", created_at=now, expires_at=expires, deleted_at=deleted))
            session.add(Message(id=name, conversation_id=name, role="user", content="synthetic", created_at=now))
        session.commit()
        assert cleanup_batch(session, limit=1) == 1
        session.rollback()
        assert len(list(session.scalars(select(Conversation)))) == 3
        assert cleanup_batch(session) == 2
        session.commit()
        assert list(session.scalars(select(Conversation.id))) == ["active"]
        assert list(session.scalars(select(Message.id))) == ["active"]
