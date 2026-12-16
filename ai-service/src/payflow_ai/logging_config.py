"""One-line JSON logs on stdout.

Containers collect stdout. A JSON object per event is the same operational
idea as a Spring Boot JSON encoder: level, message, and the correlation id
are fields a log pipeline can index, and the API key is never a field.
"""

from __future__ import annotations

import json
import logging
from datetime import UTC, datetime

from payflow_ai.correlation import current_correlation_id

_SKIP = {
    "name",
    "msg",
    "args",
    "levelname",
    "levelno",
    "pathname",
    "filename",
    "module",
    "exc_info",
    "exc_text",
    "stack_info",
    "lineno",
    "funcName",
    "created",
    "msecs",
    "relativeCreated",
    "thread",
    "threadName",
    "processName",
    "process",
    "message",
    "taskName",
    "color_message",
}
_HANDLER_NAME = "payflow-ai-json"


class JsonFormatter(logging.Formatter):
    def format(self, record: logging.LogRecord) -> str:
        payload: dict[str, object] = {
            "timestamp": datetime.now(UTC).isoformat(),
            "level": record.levelname,
            "logger": record.name,
            "message": record.getMessage(),
            "service": "payflow-ai",
        }
        correlation_id = current_correlation_id()
        if correlation_id:
            payload["correlation_id"] = correlation_id
        for key, value in record.__dict__.items():
            if key in _SKIP or key.startswith("_"):
                continue
            payload[key] = value
        if record.exc_info and record.exc_info[0] is not None:
            payload["error_type"] = record.exc_info[0].__name__
        return json.dumps(payload, default=str, separators=(",", ":"))


def configure_logging(level: str) -> None:
    """Install the JSON handler. Safe to call again: the previous handler is replaced."""
    root = logging.getLogger()
    handler = logging.StreamHandler()
    handler.name = _HANDLER_NAME
    handler.setFormatter(JsonFormatter())
    root.handlers = [existing for existing in root.handlers if existing.name != _HANDLER_NAME]
    root.addHandler(handler)
    root.setLevel(level.upper())
    # httpx debug logging can include the Authorization header.
    logging.getLogger("httpx").setLevel(logging.WARNING)
    logging.getLogger("httpcore").setLevel(logging.WARNING)
