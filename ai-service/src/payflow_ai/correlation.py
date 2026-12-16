"""Request correlation id.

Java stores this in SLF4J MDC (`correlationId`) inside
`TrafficConfiguration`. Python's equivalent of thread-local MDC for async
code is a `ContextVar`: each request sees its own value even when the
event loop is handling other requests on the same thread.
"""

from __future__ import annotations

import re
from contextvars import ContextVar, Token
from uuid import uuid4

# Same accepted shape as the Java gateway filter.
CORRELATION_PATTERN = re.compile(r"^[A-Za-z0-9_-]{8,64}$")
HEADER_NAME = "X-Correlation-ID"

_correlation_id: ContextVar[str] = ContextVar("correlation_id", default="")


def current_correlation_id() -> str:
    return _correlation_id.get()


def resolve_correlation_id(incoming: str | None) -> str:
    """Accept a caller id when it is safe to log and echo; otherwise mint one."""
    if incoming and CORRELATION_PATTERN.fullmatch(incoming):
        return incoming
    return str(uuid4())


def bind_correlation_id(value: str) -> Token[str]:
    return _correlation_id.set(value)


def reset_correlation_id(token: Token[str]) -> None:
    _correlation_id.reset(token)
