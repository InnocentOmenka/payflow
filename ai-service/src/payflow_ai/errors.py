"""Consistent error bodies.

The wallet service's `@RestControllerAdvice` returns a stable `code` and hides
the exception text. This module does the same. Provider bodies, API keys, and
the caller's question are not copied into the response.
"""

from __future__ import annotations

import logging
from typing import Any

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field
from starlette.exceptions import HTTPException

from payflow_ai.correlation import current_correlation_id, resolve_correlation_id

logger = logging.getLogger(__name__)

_HTTP_MESSAGES = {
    404: "The requested resource does not exist.",
    405: "This method is not allowed.",
}


class ApiError(Exception):
    def __init__(
        self,
        *,
        code: str,
        message: str,
        status_code: int,
        details: list[dict[str, str]] | None = None,
    ) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.status_code = status_code
        self.details = details


class FieldError(BaseModel):
    field: str
    message: str


class ErrorResponse(BaseModel):
    code: str
    message: str
    correlation_id: str = Field(min_length=1)
    details: list[FieldError] | None = None


def error_payload(
    *,
    code: str,
    message: str,
    details: list[dict[str, str]] | None = None,
) -> dict[str, Any]:
    correlation_id = current_correlation_id() or resolve_correlation_id(None)
    body = ErrorResponse(
        code=code,
        message=message,
        correlation_id=correlation_id,
        details=[FieldError.model_validate(item) for item in details] if details else None,
    )
    return body.model_dump(exclude_none=True)


def _response(status_code: int, payload: dict[str, Any]) -> JSONResponse:
    return JSONResponse(status_code=status_code, content=payload)


def validation_details(exc: RequestValidationError) -> list[dict[str, str]]:
    """Field messages only. Pydantic's default body also echoes the submitted value."""
    details: list[dict[str, str]] = []
    for error in exc.errors():
        location = [str(part) for part in error.get("loc", ()) if part not in {"body", "__root__"}]
        message = str(error.get("msg", "Invalid value"))
        prefix = "Value error, "
        if message.startswith(prefix):
            message = message[len(prefix) :]
        details.append({"field": ".".join(location) if location else "body", "message": message})
    return details[:20]


def register_exception_handlers(app: FastAPI) -> None:
    @app.exception_handler(ApiError)
    async def api_error(_request: Request, exc: ApiError) -> JSONResponse:
        logger.warning(
            "request rejected",
            extra={"event": "request.rejected", "code": exc.code, "status_code": exc.status_code},
        )
        return _response(
            exc.status_code,
            error_payload(code=exc.code, message=exc.message, details=exc.details),
        )

    @app.exception_handler(RequestValidationError)
    async def invalid_request(_request: Request, exc: RequestValidationError) -> JSONResponse:
        logger.info("request validation failed", extra={"event": "request.invalid", "status_code": 400})
        return _response(
            400,
            error_payload(
                code="INVALID_REQUEST",
                message="Request validation failed.",
                details=validation_details(exc),
            ),
        )

    @app.exception_handler(HTTPException)
    async def http_error(_request: Request, exc: HTTPException) -> JSONResponse:
        message = _HTTP_MESSAGES.get(exc.status_code, "The request could not be completed.")
        code = {404: "NOT_FOUND", 405: "METHOD_NOT_ALLOWED"}.get(exc.status_code, "HTTP_ERROR")
        return _response(exc.status_code, error_payload(code=code, message=message))

    @app.exception_handler(Exception)
    async def unhandled(_request: Request, exc: Exception) -> JSONResponse:
        logger.error(
            "unhandled error",
            extra={"event": "request.failed", "error_type": type(exc).__name__, "status_code": 500},
        )
        return _response(
            500,
            error_payload(code="INTERNAL_ERROR", message="The request could not be completed."),
        )
