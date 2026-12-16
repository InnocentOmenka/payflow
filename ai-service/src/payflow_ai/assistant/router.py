"""Private assistant endpoint, called only by the Java wallet service.

Authentication is one shared service secret in `X-Service-Token`. That is
enough because the customer is authenticated by Java, Python is reachable
only on the private network, and Python can only *suggest* tool calls: it
never reads customer data itself.
"""

from __future__ import annotations

import hmac

from fastapi import APIRouter, Header, Request

from payflow_ai.assistant.schemas import TurnRequest, TurnResponse
from payflow_ai.assistant.service import AssistantService
from payflow_ai.errors import ApiError

router = APIRouter(prefix="/assistant", tags=["assistant"])


def _authorize(request: Request, token: str | None) -> None:
    expected = request.app.state.settings.assistant_service_token.get_secret_value()
    if not expected:
        raise ApiError(code="AUTH_NOT_CONFIGURED", message="The assistant is not configured.", status_code=503)
    # compare_digest takes the same time whether the first or last byte differs,
    # so response timing does not leak how much of a guessed token was right.
    if token is None or not hmac.compare_digest(token.encode(), expected.encode()):
        raise ApiError(code="UNAUTHENTICATED", message="Authentication failed.", status_code=401)


@router.post("/turn", response_model=TurnResponse, response_model_exclude_none=True)
async def turn(body: TurnRequest, request: Request, x_service_token: str | None = Header(default=None)) -> TurnResponse:
    _authorize(request, x_service_token)
    settings = request.app.state.settings
    provider = request.app.state.provider
    # Tool results contain customer data. Sending them to an external model is
    # an explicit deployment decision, off by default.
    if not (getattr(provider, "customer_data_safe", False) or settings.assistant_allow_external_provider):
        raise ApiError(code="CUSTOMER_PROVIDER_DISABLED", message="The assistant is not available.", status_code=503)
    return await AssistantService(provider, request.app.state.knowledge).turn(body.messages)
