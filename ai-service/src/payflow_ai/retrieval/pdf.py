"""Bounded PDF input extraction. Extracted content is always untrusted."""
from dataclasses import dataclass
from io import BytesIO
from pypdf import PdfReader


@dataclass(frozen=True)
class PdfPage:
    number: int
    text: str


def extract_pdf(data: bytes, *, max_bytes: int = 5_000_000, max_pages: int = 100, max_characters: int = 500_000) -> list[PdfPage]:
    if not data.startswith(b"%PDF-") or len(data) > max_bytes:
        raise ValueError("Invalid or oversized PDF")
    try:
        reader = PdfReader(BytesIO(data), strict=True)
        if reader.is_encrypted or len(reader.pages) > max_pages:
            raise ValueError("Encrypted or oversized PDF")
        pages = []
        total = 0
        for number, page in enumerate(reader.pages, 1):
            text = page.extract_text() or ""
            total += len(text)
            if total > max_characters:
                raise ValueError("PDF text exceeds limit")
            pages.append(PdfPage(number=number, text=text))
        return pages
    except ValueError:
        raise
    except Exception as exc:
        raise ValueError("Invalid PDF") from exc
