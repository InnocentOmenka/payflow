"""HTTP middleware for correlation and request size.

`CorrelationMiddleware` matches the Java `OncePerRequestFilter`: read
`X-Correlation-ID`, replace values that are unsafe to put in a log line,
echo the id, and clear it when the request finishes.

The size limit refuses a declared body over 16 KiB before the JSON parser
runs. The chat contract accepts at most 2,000 characters, so anything larger
is not a valid client of this milestone.
"""

from __future__ import annotations

import json
import logging

from starlette.types import ASGIApp, Message, Receive, Scope, Send

from payflow_ai.correlation import (
    HEADER_NAME,
    bind_correlation_id,
    current_correlation_id,
    reset_correlation_id,
    resolve_correlation_id,
)
from payflow_ai.errors import error_payload

logger = logging.getLogger(__name__)

MAX_BODY_BYTES = 16_384
_HEADER = HEADER_NAME.lower().encode("ascii")


class CorrelationMiddleware:
    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        incoming = _header(scope, _HEADER)
        correlation_id = resolve_correlation_id(incoming)
        token = bind_correlation_id(correlation_id)
        status_code = 500

        async def send_with_correlation(message: Message) -> None:
            nonlocal status_code
            if message["type"] == "http.response.start":
                status_code = int(message["status"])
                headers = [
                    (key, value)
                    for key, value in message.get("headers", [])
                    if key.lower() != _HEADER
                ]
                headers.append((_HEADER, correlation_id.encode("ascii")))
                message = {**message, "headers": headers}
            await send(message)

        try:
            await self.app(scope, receive, send_with_correlation)
        finally:
            _log_request(scope, status_code)
            reset_correlation_id(token)


class RequestSizeMiddleware:
    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return
        length = _content_length(scope)
        if length is not None and (length < 0 or length > MAX_BODY_BYTES):
            payload = error_payload(
                code="INVALID_REQUEST",
                message="Request body exceeds the 16 KiB limit.",
            )
            body = json.dumps(payload).encode("utf-8")
            await send(
                {
                    "type": "http.response.start",
                    "status": 400,
                    "headers": [
                        (b"content-type", b"application/json"),
                        (b"content-length", str(len(body)).encode("ascii")),
                    ],
                }
            )
            await send({"type": "http.response.body", "body": body})
            return
        await self.app(scope, receive, send)


def _header(scope: Scope, name: bytes) -> str | None:
    for key, value in scope.get("headers", []):
        if key.lower() == name:
            return value.decode("latin-1")
    return None


def _content_length(scope: Scope) -> int | None:
    raw = _header(scope, b"content-length")
    if raw is None:
        return None
    try:
        return int(raw)
    except ValueError:
        return MAX_BODY_BYTES + 1


def _log_request(scope: Scope, status_code: int) -> None:
    path = scope.get("path", "")
    quiet = path.endswith("/health") or path.endswith("/ready")
    logger.log(
        logging.DEBUG if quiet else logging.INFO,
        "request completed",
        extra={
            "event": "http.request",
            "http_method": scope.get("method", ""),
            "path": path,
            "status_code": status_code,
            "correlation_id": current_correlation_id(),
        },
    )
