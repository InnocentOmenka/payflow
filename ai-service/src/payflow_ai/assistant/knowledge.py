"""Retrieval over PayFlow's own help articles (the "R" in RAG).

Why retrieval at all? The model does not know how PayFlow works. Instead of
fine-tuning, we look up the most relevant help passages for each question and
put them in the prompt. The model answers from that text and cites it, and we
can check the citations because we know which passages we supplied.

Pipeline, built once at startup:
    markdown article -> split at "## " headings -> one Passage per section
    -> embed each passage -> keep the vectors in memory

At question time: embed the question, score every passage by cosine
similarity, return the best few above a minimum score.

The corpus is ~20 passages, so a list scan is the right "vector database".
A real index (pgvector, Chroma) only pays off at thousands of passages.
"""

from __future__ import annotations

import hashlib
import math
import re
from dataclasses import dataclass
from pathlib import Path

from payflow_ai.retrieval.similarity import EmbeddingProvider, cosine_similarity

KNOWLEDGE_DIR = Path(__file__).parent / "knowledge"
_WORD = re.compile(r"[a-z0-9]+")
_STOPWORDS = frozenset(
    "a an and are as at be by can do does for from has have how i if in is it its my of on or so that the "
    "this to was what when where which why will with you your".split()
)


@dataclass(frozen=True)
class Passage:
    id: str  # stable citation id, e.g. "statuses-1"
    title: str  # "What transaction statuses mean: Status meanings"
    text: str


class HashingEmbedder:
    """A dependency-free embedding: hashed bag of words, L2-normalised.

    Each word is hashed to one of `dimensions` slots (the "hashing trick"),
    so no vocabulary has to be stored. Similar wording gives similar vectors.
    Unlike a neural model it has no notion of synonyms ("money" vs "funds"),
    which is fine for a small, consistently worded help centre. It satisfies
    the same `EmbeddingProvider` protocol as a neural model, so swapping in
    one later changes a single constructor call.
    """

    def __init__(self, dimensions: int = 512) -> None:
        self.dimensions = dimensions

    def embed(self, texts: list[str]) -> list[list[float]]:
        return [self._embed_one(text) for text in texts]

    def _embed_one(self, text: str) -> list[float]:
        vector = [0.0] * self.dimensions
        for word in _WORD.findall(text.lower()):
            if len(word) < 2 or word in _STOPWORDS:
                continue
            digest = hashlib.blake2b(_stem(word).encode(), digest_size=8).digest()
            slot = int.from_bytes(digest[:4], "big") % self.dimensions
            sign = 1.0 if digest[4] % 2 == 0 else -1.0  # signed hashing cancels collisions on average
            vector[slot] += sign
        norm = math.sqrt(sum(x * x for x in vector))
        return [x / norm for x in vector] if norm else vector


def _stem(word: str) -> str:
    """Tiny suffix stripper so 'transfers' and 'transfer' share a slot."""
    for suffix in ("ing", "ed", "es", "s"):
        if len(word) > len(suffix) + 3 and word.endswith(suffix):
            return word[: -len(suffix)]
    return word


def load_passages(directory: Path = KNOWLEDGE_DIR) -> list[Passage]:
    passages = []
    for path in sorted(directory.glob("*.md")):
        article = ""
        sections = re.split(r"^## ", path.read_text(encoding="utf-8"), flags=re.MULTILINE)
        for index, section in enumerate(sections):
            if index == 0:
                article = section.strip().removeprefix("# ").strip()
                continue
            heading, _, body = section.partition("\n")
            passages.append(Passage(id=f"{path.stem}-{index}", title=f"{article}: {heading.strip()}", text=body.strip()))
    return passages


class KnowledgeBase:
    def __init__(self, passages: list[Passage], embedder: EmbeddingProvider, min_score: float = 0.10) -> None:
        if not passages:
            raise ValueError("Knowledge base is empty")
        self._embedder = embedder
        self._min_score = min_score
        self._passages = passages
        # The title is embedded too: headings carry strong topical words.
        self._vectors = embedder.embed([f"{p.title}\n{p.text}" for p in passages])

    def search(self, query: str, limit: int = 3) -> list[Passage]:
        if not query.strip():
            return []
        query_vector = self._embedder.embed([query])[0]
        if not any(query_vector):
            return []  # nothing but stopwords
        scored = [(cosine_similarity(query_vector, vector), passage) for vector, passage in zip(self._vectors, self._passages)]
        scored.sort(key=lambda item: (-item[0], item[1].id))
        return [passage for score, passage in scored[:limit] if score >= self._min_score]

    def get(self, passage_id: str) -> Passage | None:
        return next((p for p in self._passages if p.id == passage_id), None)


def default_knowledge_base() -> KnowledgeBase:
    return KnowledgeBase(load_passages(), HashingEmbedder())
