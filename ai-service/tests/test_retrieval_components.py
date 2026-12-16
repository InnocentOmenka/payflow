import asyncio
import json
import pytest
from pypdf import PdfWriter
from io import BytesIO
from payflow_ai.llm.models import Completion, TokenUsage
from payflow_ai.retrieval.embeddings import SentenceTransformerEmbeddings
from payflow_ai.retrieval.pdf import extract_pdf
from payflow_ai.retrieval.rag import Evidence, answer
from tests.fakes import ScriptedProvider


def test_local_embedding_batch_and_normalization(tmp_path):
    class Fake:
        def __init__(self, path, **kw):
            assert kw == {"local_files_only": True, "trust_remote_code": False}
        def encode(self, texts, **kw):
            assert kw["normalize_embeddings"]
            return [[1.0, 0.0] for _ in texts]
    adapter = SentenceTransformerEmbeddings(str(tmp_path), model_factory=Fake)
    assert adapter.embed(["one", "two"]) == [[1.0, 0.0], [1.0, 0.0]]


def test_pdf_extracts_page_metadata_and_rejects_invalid():
    writer = PdfWriter()
    writer.add_blank_page(width=100, height=100)
    output = BytesIO()
    writer.write(output)
    assert extract_pdf(output.getvalue())[0].number == 1
    with pytest.raises(ValueError): extract_pdf(b"not a pdf")


def test_rag_citations_and_insufficient_evidence():
    raw = json.dumps({"answer": "A transfer can be pending.", "citations": [{"document_id": "doc", "page": 1}], "insufficient_evidence": False})
    provider = ScriptedProvider(Completion(content=raw, model="fake", usage=TokenUsage()))
    result = asyncio.run(answer("What is pending?", [Evidence("doc", 1, "Pending means processing.", 0.8)], provider))
    assert result.citations[0].document_id == "doc"
    assert asyncio.run(answer("question", [], provider)).insufficient_evidence
    with pytest.raises(ValueError):
        asyncio.run(answer("question", [Evidence("other", 1, "text", 0.8)], provider))
