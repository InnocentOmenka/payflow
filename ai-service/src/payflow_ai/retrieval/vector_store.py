"""Chroma adapter for isolated local collections; caller must verify metadata in PostgreSQL."""
from pathlib import Path
import hashlib
import json


class ChromaStore:
    def __init__(self, directory: str, client_factory=None):
        if not directory:
            raise ValueError("A private persistent directory is required")
        if client_factory is None:
            import chromadb
            client_factory = chromadb.PersistentClient
        self.client = client_factory(path=str(Path(directory)))
        self.private = self.client.get_or_create_collection("payflow_private", metadata={"hnsw:space": "cosine"})
        self.shared = self.client.get_or_create_collection("payflow_shared", metadata={"hnsw:space": "cosine"})

    @staticmethod
    def _owner(customer_id: str, tenant_id: str | None):
        if not customer_id:
            raise ValueError("Verified customer required")
        return {"$and": [{"customer_id": {"$eq": customer_id}}, {"tenant_id": {"$eq": tenant_id or ""}}]}

    def upsert_private(self, *, customer_id: str, tenant_id: str | None, ids: list[str], vectors: list[list[float]], texts: list[str], metadata: list[dict]):
        if not (len(ids) == len(vectors) == len(texts) == len(metadata)):
            raise ValueError("Mismatched vector batch")
        self._owner(customer_id, tenant_id)
        values = [{**item, "customer_id": customer_id, "tenant_id": tenant_id or ""} for item in metadata]
        scoped_ids = [hashlib.sha256(json.dumps([customer_id, tenant_id, item], separators=(",", ":")).encode()).hexdigest() for item in ids]
        self.private.upsert(ids=scoped_ids, embeddings=vectors, documents=texts, metadatas=values)

    def query_private(self, *, customer_id: str, tenant_id: str | None, vector: list[float], limit: int = 5):
        result = self.private.query(query_embeddings=[vector], n_results=limit, where=self._owner(customer_id, tenant_id), include=["documents", "metadatas", "distances"])
        for metadata in result.get("metadatas", [[]])[0]:
            if metadata.get("customer_id") != customer_id or metadata.get("tenant_id") != (tenant_id or ""):
                raise ValueError("Vector store returned unauthorized metadata")
        return result

    def delete_private_document(self, *, customer_id: str, tenant_id: str | None, document_id: str):
        self.private.delete(where={"$and": [{"customer_id": {"$eq": customer_id}}, {"tenant_id": {"$eq": tenant_id or ""}}, {"document_id": {"$eq": document_id}}]})
