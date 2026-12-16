"""Index text extracted from a synthetic or pre-approved private PDF."""
from payflow_ai.retrieval.chunking import chunk_text
from payflow_ai.retrieval.pdf import extract_pdf


def index_private_pdf(data, document_id, customer_id, tenant_id, embeddings, store, *, chunk_size=1000, overlap=100):
    if not document_id or not customer_id:
        raise ValueError("Document and verified owner are required")
    ids, texts, metadata = [], [], []
    for page in extract_pdf(data):
        for index, text in enumerate(chunk_text(page.text, size=chunk_size, overlap=overlap)):
            ids.append(f"{document_id}:{page.number}:{index}")
            texts.append(text)
            metadata.append({"document_id": document_id, "page": page.number, "chunk": index})
    if not texts:
        return 0
    vectors = embeddings.embed(texts)
    store.upsert_private(customer_id=customer_id, tenant_id=tenant_id, ids=ids, vectors=vectors, texts=texts, metadata=metadata)
    return len(texts)
