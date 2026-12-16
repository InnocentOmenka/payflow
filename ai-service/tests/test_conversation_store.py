from dataclasses import replace

from sqlalchemy import create_engine
from sqlalchemy.orm import Session

from payflow_ai.persistence.conversations import Base, create_conversation, delete_conversation, get_conversation
from payflow_ai.security.authorization import Principal


def test_owner_isolation_and_immediate_deletion():
    engine = create_engine("sqlite://")
    Base.metadata.create_all(engine)
    owner = Principal("customer-a", "tenant-a", "facade", frozenset(), "req", "jti")
    with Session(engine) as session:
        conversation = create_conversation(session, owner)
        identifier = conversation.id
        assert get_conversation(session, owner, identifier) is not None
        assert get_conversation(session, replace(owner, customer_id="customer-b"), identifier) is None
        assert get_conversation(session, replace(owner, tenant_id="tenant-b"), identifier) is None
        assert not delete_conversation(session, replace(owner, customer_id="customer-b"), identifier)
        assert delete_conversation(session, owner, identifier)
        assert get_conversation(session, owner, identifier) is None
