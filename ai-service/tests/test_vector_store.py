from payflow_ai.retrieval.vector_store import ChromaStore


class Collection:
    def __init__(self): self.calls = []
    def upsert(self, **kw): self.calls.append(kw)
    def delete(self, **kw): self.calls.append(kw)
    def query(self, **kw):
        self.calls.append(kw)
        return {"metadatas": [[{"customer_id": "a", "tenant_id": "t"}]]}


class Client:
    def __init__(self, path): self.collections = {}
    def get_or_create_collection(self, name, metadata):
        self.collections[name] = Collection()
        return self.collections[name]


def test_vector_owner_filters_and_scoped_ids(tmp_path):
    store = ChromaStore(str(tmp_path), client_factory=Client)
    kwargs = dict(ids=["document:1"], vectors=[[1.0, 0.0]], texts=["synthetic"], metadata=[{"document_id": "document"}])
    store.upsert_private(customer_id="a", tenant_id="t", **kwargs)
    store.upsert_private(customer_id="b", tenant_id="t", **kwargs)
    assert store.private.calls[0]["ids"] != store.private.calls[1]["ids"]
    store.query_private(customer_id="a", tenant_id="t", vector=[1, 0])
    assert store.private.calls[-1]["where"] == {"$and": [{"customer_id": {"$eq": "a"}}, {"tenant_id": {"$eq": "t"}}]}
    store.delete_private_document(customer_id="a", tenant_id="t", document_id="document")
    assert store.private.calls[-1]["where"]["$and"][-1] == {"document_id": {"$eq": "document"}}
