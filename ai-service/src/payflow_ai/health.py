"""Liveness and readiness.

`/health` means the process can answer HTTP, like a liveness probe.
`/ready` means this process has the configuration required to call the model.
Readiness does not call Groq: a live probe would spend quota and couple
restarts to provider latency.
"""

from __future__ import annotations

from typing import Literal

from fastapi import APIRouter, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel

from payflow_ai import __version__
from payflow_ai.config import Settings

router = APIRouter(tags=["health"])


class HealthResponse(BaseModel):
    status: Literal["up"]
    service: str
    version: str


class ReadinessResponse(BaseModel):
    status: Literal["ready", "not_ready"]
    checks: dict[str, Literal["ok", "missing"]]


def readiness_checks(settings: Settings) -> dict[str, Literal["ok", "missing"]]:
    key = settings.llm_api_key.get_secret_value().strip()
    return {
        "model": "ok" if settings.llm_model.strip() else "missing",
        "credentials": "ok" if key else "missing",
    }


@router.get("/health", response_model=HealthResponse)
def health() -> HealthResponse:
    return HealthResponse(status="up", service="payflow-ai", version=__version__)


@router.get("/ready", response_model=ReadinessResponse)
def ready(request: Request) -> ReadinessResponse | JSONResponse:
    checks = readiness_checks(request.app.state.settings)
    ready_now = all(value == "ok" for value in checks.values())
    body = ReadinessResponse(status="ready" if ready_now else "not_ready", checks=checks)
    if not ready_now:
        return JSONResponse(status_code=503, content=body.model_dump())
    return body
