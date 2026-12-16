"""Owner-scoped local RAG prototype; no external customer-data processing."""
from datetime import datetime, timedelta, timezone

from fastapi import APIRouter, Depends, Request
from pydantic import BaseModel, ConfigDict, Field, field_validator
from sqlalchemy import select
from sqlalchemy.orm import Session

from payflow_ai.documents.models import Document, DocumentChunk
from payflow_ai.errors import ApiError
from payflow_ai.persistence.router import get_session
from payflow_ai.retrieval.chunking import chunk_text
from payflow_ai.retrieval.rag import Evidence, GroundedAnswer, answer
from payflow_ai.retrieval.similarity import cosine_similarity
from payflow_ai.security.authorization import Principal
from payflow_ai.security.dependencies import require_scope

router = APIRouter(tags=["private documents and RAG"])


class Page(BaseModel):
    model_config = ConfigDict(extra="forbid")
    page: int = Field(ge=1, le=100)
    text: str = Field(min_length=1, max_length=8000)

    @field_validator("text")
    @classmethod
    def text_valid(cls, text):
        text = text.strip()
        if not text or "\x00" in text:
            raise ValueError("Invalid page text")
        return text


class DocumentRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    pages: list[Page] = Field(min_length=1, max_length=10)


class AskRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    question: str = Field(min_length=1, max_length=2000)

    @field_validator("question")
    @classmethod
    def valid(cls, value):
        value = value.strip()
        if not value or "\x00" in value:
            raise ValueError("Invalid question")
        return value


class DocumentResponse(BaseModel):
    model_config = ConfigDict(from_attributes=True)
    id: str
    created_at: datetime
    expires_at: datetime


def embeddings(request: Request):
    provider = getattr(request.app.state, "embeddings", None)
    if getattr(provider, "customer_data_safe", False) is not True:
        raise ApiError(code="EMBEDDINGS_NOT_CONFIGURED", message="Local embeddings are not configured.", status_code=503)
    return provider


def visible(owner, now):
    return (Document.customer_id == owner.customer_id, Document.tenant_id == owner.tenant_id,
            Document.deleted_at.is_(None), Document.expires_at > now)


@router.post("/documents", response_model=DocumentResponse, status_code=201)
def create_document(body: DocumentRequest, request: Request,
                    owner: Principal = Depends(require_scope("ai:document:write")), session: Session = Depends(get_session)):
    model = embeddings(request)
    if len({p.page for p in body.pages}) != len(body.pages):
        raise ApiError(code="INVALID_REQUEST", message="Page numbers must be unique.", status_code=400)
    pages = [(page.page, part) for page in body.pages for part in chunk_text(page.text)]
    try:
        vectors = model.embed([text for _, text in pages])
        if len(vectors) != len(pages) or not vectors:
            raise ValueError("Embedding count mismatch")
        for vector in vectors:
            cosine_similarity(vector, vector)
        if len({len(vector) for vector in vectors}) != 1:
            raise ValueError("Embedding dimensions differ")
    except Exception as exc:
        raise ApiError(code="EMBEDDING_ERROR", message="Document indexing failed.", status_code=502) from exc
    now = datetime.now(timezone.utc)
    item = Document(customer_id=owner.customer_id, tenant_id=owner.tenant_id, created_at=now, expires_at=now + timedelta(days=30))
    session.add(item)
    session.flush()
    session.add_all([DocumentChunk(document_id=item.id, page=page, content=text, vector=vector)
                     for (page, text), vector in zip(pages, vectors)])
    session.commit()
    session.refresh(item)
    return item


@router.get("/documents/{document_id}", response_model=DocumentResponse)
def get_document(document_id: str, owner: Principal = Depends(require_scope("ai:document:read")), session: Session = Depends(get_session)):
    item = session.scalar(select(Document).where(Document.id == document_id, *visible(owner, datetime.now(timezone.utc))))
    if item is None:
        raise ApiError(code="NOT_FOUND", message="The requested resource does not exist.", status_code=404)
    return item


@router.delete("/documents/{document_id}", status_code=204)
def delete_document(document_id: str, owner: Principal = Depends(require_scope("ai:document:delete")), session: Session = Depends(get_session)):
    item = session.scalar(select(Document).where(Document.id == document_id, *visible(owner, datetime.now(timezone.utc))).with_for_update())
    if item is None:
        raise ApiError(code="NOT_FOUND", message="The requested resource does not exist.", status_code=404)
    item.deleted_at = datetime.now(timezone.utc)
    session.commit()


@router.post("/rag/answers", response_model=GroundedAnswer)
async def rag_answer(body: AskRequest, request: Request, owner: Principal = Depends(require_scope("ai:document:read")), session: Session = Depends(get_session)):
    if "ai:chat" not in owner.scopes:
        raise ApiError(code="UNAUTHENTICATED", message="Authentication failed.", status_code=401)
    model = embeddings(request)
    provider = getattr(request.app.state, "provider", None)
    if getattr(provider, "customer_data_safe", False) is not True:
        raise ApiError(code="CUSTOMER_PROVIDER_DISABLED", message="Customer data processing is not configured.", status_code=503)
    rows = list(session.execute(select(DocumentChunk, Document.id).join(Document, DocumentChunk.document_id == Document.id)
                                .where(*visible(owner, datetime.now(timezone.utc))).limit(1001)))
    if len(rows) > 1000:
        raise ApiError(code="RETRIEVAL_LIMIT", message="Document collection exceeds the supported limit.", status_code=503)
    try:
        vectors = model.embed([body.question])
        if len(vectors) != 1:
            raise ValueError("Embedding count mismatch")
        evidence = [Evidence(document_id=doc_id, page=chunk.page, content=chunk.content,
                             score=cosine_similarity(vectors[0], chunk.vector)) for chunk, doc_id in rows]
        evidence.sort(key=lambda item: item.score, reverse=True)
        result = await answer(body.question, evidence[:5], provider)
        cited = {item.document_id for item in result.citations}
        if cited:
            session.expire_all()
            permitted = set(session.scalars(select(Document.id).where(Document.id.in_(cited), *visible(owner, datetime.now(timezone.utc)))))
            if permitted != cited:
                raise ValueError("Evidence is no longer available")
        return result
    except Exception as exc:
        raise ApiError(code="RAG_ERROR", message="The question could not be answered.", status_code=502) from exc
