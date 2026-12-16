"""Durable reply idempotency and delegation replay records."""
from alembic import op
import sqlalchemy as sa

revision = "0002_reply_requests"
down_revision = "0001_conversations"
branch_labels = None
depends_on = None


def upgrade():
    op.create_table("conversation_reply_requests",
        sa.Column("id", sa.String(64), primary_key=True),
        sa.Column("conversation_id", sa.String(36), sa.ForeignKey("conversations.id", ondelete="CASCADE"), nullable=False),
        sa.Column("delegation_id_hash", sa.String(64), nullable=False, unique=True),
        sa.Column("input_hash", sa.String(64), nullable=False),
        sa.Column("state", sa.String(16), nullable=False),
        sa.Column("response_json", sa.Text()),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("conversation_id", "id", name="uq_reply_conversation_id"))
    op.create_table("delegation_uses", sa.Column("id", sa.String(64), primary_key=True),
                    sa.Column("created_at", sa.DateTime(timezone=True), nullable=False))


def downgrade():
    op.drop_table("delegation_uses")
    op.drop_table("conversation_reply_requests")
