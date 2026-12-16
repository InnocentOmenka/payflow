"""Owner-scoped private documents and embeddings."""
from alembic import op
import sqlalchemy as sa

revision = "0003_documents"
down_revision = "0002_reply_requests"
branch_labels = None
depends_on = None


def upgrade():
    op.create_table("ai_documents", sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("customer_id", sa.String(255), nullable=False), sa.Column("tenant_id", sa.String(255)),
        sa.Column("created_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False), sa.Column("deleted_at", sa.DateTime(timezone=True)))
    op.create_index("ix_ai_documents_owner", "ai_documents", ["customer_id", "tenant_id", "id"])
    op.create_table("ai_document_chunks", sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("document_id", sa.String(36), sa.ForeignKey("ai_documents.id", ondelete="CASCADE"), nullable=False),
        sa.Column("page", sa.Integer(), nullable=False), sa.Column("content", sa.Text(), nullable=False), sa.Column("vector", sa.JSON(), nullable=False))
    op.create_index("ix_ai_document_chunks_document_id", "ai_document_chunks", ["document_id"])


def downgrade():
    op.drop_table("ai_document_chunks")
    op.drop_table("ai_documents")
