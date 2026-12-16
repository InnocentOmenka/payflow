"""In-memory semantic search over pre-authorized synthetic or local documents."""
from dataclasses import dataclass
from payflow_ai.retrieval.similarity import EmbeddingProvider, cosine_similarity


@dataclass(frozen=True)
class SearchChunk:
    id: str
    content: str
    vector: list[float]
    customer_id: str | None
    tenant_id: str | None
    shared: bool = False


def semantic_search(query: str, chunks: list[SearchChunk], embeddings: EmbeddingProvider,
                    customer_id: str, tenant_id: str | None, *, include_shared: bool = False, limit: int = 5):
    if not query.strip() or not 1 <= limit <= 100:
        raise ValueError("Invalid search request")
    vectors = embeddings.embed([query])
    if len(vectors) != 1:
        raise ValueError("Embedding provider must return one vector per input")
    eligible = [chunk for chunk in chunks if (chunk.shared and include_shared and chunk.customer_id is None and chunk.tenant_id is None)
                or (not chunk.shared and chunk.customer_id == customer_id and chunk.tenant_id == tenant_id)]
    scored = [(cosine_similarity(vectors[0], chunk.vector), chunk) for chunk in eligible]
    return sorted(scored, key=lambda entry: (-entry[0], entry[1].id))[:limit]
