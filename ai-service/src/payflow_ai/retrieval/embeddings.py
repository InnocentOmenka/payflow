"""Locally loaded Sentence Transformers embeddings; never download models."""
import math
from pathlib import Path


class SentenceTransformerEmbeddings:
    customer_data_safe = True
    def __init__(self, model_path: str, batch_size: int = 32, model_factory=None):
        if not Path(model_path).is_dir():
            raise ValueError("Embedding model must be an existing local directory")
        if not 1 <= batch_size <= 256:
            raise ValueError("Invalid embedding batch size")
        if model_factory is None:
            from sentence_transformers import SentenceTransformer
            model_factory = SentenceTransformer
        self.model = model_factory(model_path, local_files_only=True, trust_remote_code=False)
        self.batch_size = batch_size

    def embed(self, texts: list[str]) -> list[list[float]]:
        if not texts:
            return []
        if any(not isinstance(text, str) or not text.strip() for text in texts):
            raise ValueError("Embedding input must contain non-empty text")
        output = self.model.encode(texts, batch_size=self.batch_size, normalize_embeddings=True, show_progress_bar=False)
        vectors = [[float(x) for x in row] for row in output]
        if len(vectors) != len(texts):
            raise ValueError("Embedding count mismatch")
        for vector in vectors:
            if not vector or any(not math.isfinite(x) for x in vector) or not math.isclose(math.hypot(*vector), 1, rel_tol=1e-4, abs_tol=1e-4):
                raise ValueError("Embedding must be finite and normalized")
        return vectors
