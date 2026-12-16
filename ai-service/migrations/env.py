"""Alembic uses PAYFLOW_AI_DATABASE_URL; never embeds credentials in config."""
import os
from alembic import context
from sqlalchemy import create_engine, pool
from payflow_ai.persistence.conversations import Base
from payflow_ai.persistence import replies  # noqa: F401
from payflow_ai.documents import models  # noqa: F401

url = os.environ.get("PAYFLOW_AI_DATABASE_URL")
if not url:
    raise RuntimeError("PAYFLOW_AI_DATABASE_URL is required")
if context.is_offline_mode():
    context.configure(url=url, target_metadata=Base.metadata, literal_binds=True, dialect_opts={"paramstyle": "named"})
    with context.begin_transaction():
        context.run_migrations()
else:
    engine = create_engine(url, poolclass=pool.NullPool)
    with engine.connect() as connection:
        context.configure(connection=connection, target_metadata=Base.metadata)
        with context.begin_transaction():
            context.run_migrations()
    engine.dispose()
