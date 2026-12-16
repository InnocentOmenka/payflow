"""Fail-closed authorization for protected APIs using configured public JWKS files."""
import json
from pathlib import Path
from typing import Callable

import jwt
from fastapi import Request
from payflow_ai.correlation import current_correlation_id
from payflow_ai.errors import ApiError
from payflow_ai.security.authorization import AuthorizationError, AuthorizationPolicy, Principal, authorize


def _keys(path: str) -> dict[str, object]:
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    entries = data["keys"]
    result: dict[str, object] = {}
    for item in entries:
        kid = item.get("kid")
        if not isinstance(kid, str) or not kid or kid in result or item.get("kty") not in {"RSA", "EC"} or any(k in item for k in ("d", "p", "q", "dp", "dq", "qi", "oth")):
            raise ValueError("Invalid public JWKS")
        if item.get("use", "sig") != "sig":
            continue
        result[kid] = jwt.PyJWK.from_dict(item).key
    if not result:
        raise ValueError("No verification keys")
    return result


def require_scope(scope: str) -> Callable[[Request], Principal]:
    def dependency(request: Request) -> Principal:
        settings = request.app.state.settings
        config = (settings.auth_service_issuer, settings.auth_delegation_issuer,
                  settings.auth_service_id, settings.auth_service_permission,
                  settings.auth_service_jwks_path, settings.auth_delegation_jwks_path)
        if not all(config):
            raise ApiError(code="AUTH_NOT_CONFIGURED", message="Authorization is not configured.", status_code=503)
        header = request.headers.get("authorization", "")
        delegated = request.headers.get("x-payflow-authorization-context", "")
        if not header.startswith("Bearer ") or not delegated or not request.headers.get("x-correlation-id"):
            raise ApiError(code="UNAUTHENTICATED", message="Authentication failed.", status_code=401)
        try:
            service_keys = _keys(settings.auth_service_jwks_path)
            delegation_keys = _keys(settings.auth_delegation_jwks_path)
            policy = AuthorizationPolicy(settings.auth_service_issuer, settings.auth_delegation_issuer,
                "payflow-ai-api", settings.auth_service_id, settings.auth_service_permission,
                maximum_lifetime_seconds=settings.auth_delegation_max_seconds)
            return authorize(header[7:], delegated, current_correlation_id(), scope, policy,
                             service_keys.get, delegation_keys.get)
        except (AuthorizationError, OSError, ValueError, TypeError, KeyError, jwt.PyJWTError):
            raise ApiError(code="UNAUTHENTICATED", message="Authentication failed.", status_code=401) from None
    return dependency
