"""Opt-in: use only a disposable database already migrated to head."""
import os
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier
from uuid import uuid4

import pytest
from sqlalchemy import create_engine, select
from sqlalchemy.orm import Session
from payflow_ai.errors import ApiError
from payflow_ai.persistence.conversations import Conversation, create_conversation
from payflow_ai.persistence.replies import ReplyRequest, prepare
from payflow_ai.security.authorization import Principal


@pytest.mark.skipif(not os.environ.get("TEST_PG_URL"), reason="disposable PostgreSQL not configured")
def test_concurrent_idempotency_and_owner_isolation():
    engine = create_engine(os.environ["TEST_PG_URL"])
    identity = str(uuid4())
    owner = Principal(identity, "tenant-a", "facade", frozenset(), "request", "jti")
    with Session(engine) as session:
        item = create_conversation(session, owner)
        session.commit()
        identifier = item.id
    barrier = Barrier(2)
    def attempt(n):
        with Session(engine) as session:
            principal = Principal(identity, "tenant-a", "facade", frozenset(), "request", f"{identity}-{n}")
            barrier.wait()
            try:
                prepare(session, principal, identifier, "synthetic message", "same-key", 12000)
                return "accepted"
            except ApiError as exc:
                return exc.code
    with ThreadPoolExecutor(max_workers=2) as pool:
        outcomes = list(pool.map(attempt, range(2)))
    assert outcomes.count("accepted") == 1
    assert set(outcomes) <= {"accepted", "REQUEST_IN_PROGRESS", "REQUEST_REPLAYED"}
    with Session(engine) as session:
        assert len(list(session.scalars(select(ReplyRequest).where(ReplyRequest.conversation_id == identifier)))) == 1
        other = Principal("other", "tenant-a", "facade", frozenset(), "request", "other")
        with pytest.raises(ApiError) as denied:
            prepare(session, other, identifier, "hello", "key", 12000)
        assert denied.value.status_code == 404
    engine.dispose()
