"""Deterministic cosine similarity for validated embedding vectors."""
import math
from collections.abc import Sequence
from typing import Protocol


class EmbeddingProvider(Protocol):
    def embed(self, texts: list[str]) -> list[list[float]]:
        """Return one embedding for each text."""


def cosine_similarity(left: Sequence[float], right: Sequence[float]) -> float:
    if not left or len(left) != len(right):
        raise ValueError("Vectors must have the same non-zero dimension")
    if not all(math.isfinite(x) for x in (*left, *right)):
        raise ValueError("Vectors must contain finite values")
    # Scaling avoids overflow for finite input magnitudes.
    left_scale = max(abs(x) for x in left)
    right_scale = max(abs(x) for x in right)
    if not left_scale or not right_scale:
        raise ValueError("Zero vectors have no cosine similarity")
    a = [x / left_scale for x in left]
    b = [x / right_scale for x in right]
    return max(-1.0, min(1.0, math.fsum(x * y for x, y in zip(a, b)) /
                         (math.sqrt(math.fsum(x * x for x in a)) * math.sqrt(math.fsum(y * y for y in b)))))
