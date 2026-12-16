"""Split extracted untrusted text into bounded overlapping chunks."""


def chunk_text(text: str, size: int = 1000, overlap: int = 100) -> list[str]:
    if size < 1 or overlap < 0 or overlap >= size:
        raise ValueError("Invalid chunk size or overlap")
    text = text.strip()
    if not text:
        return []
    result = []
    start = 0
    while start < len(text):
        end = min(start + size, len(text))
        result.append(text[start:end])
        if end == len(text):
            break
        start = end - overlap
    return result
