import pytest
from payflow_ai.retrieval.chunking import chunk_text
from payflow_ai.retrieval.search import SearchChunk, semantic_search


class FakeEmbeddings:
    def embed(self, texts):
        return [[1.0, 0.0] for _ in texts]


def test_search_filters_ownership_before_scoring():
    chunks = [SearchChunk("mine", "mine", [1, 0], "a", "t"),
              SearchChunk("other", "other", [1, 0], "b", "t"),
              SearchChunk("tenant", "other tenant", [1, 0], "a", "other"),
              SearchChunk("shared", "public", [0, 1], None, None, True)]
    assert [item.id for _, item in semantic_search("query", chunks, FakeEmbeddings(), "a", "t")] == ["mine"]
    assert [item.id for _, item in semantic_search("query", chunks, FakeEmbeddings(), "a", "t", include_shared=True)] == ["mine", "shared"]


def test_chunk_overlap_and_validation():
    assert chunk_text("abcdefgh", 4, 1) == ["abcd", "defg", "gh"]
    with pytest.raises(ValueError):
        chunk_text("test", 4, 4)
