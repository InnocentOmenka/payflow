"""Verify service and delegated JWTs using explicitly trusted public keys.

Key resolution is supplied by the composition root; never use a URL or key
from a token header. The caller must authenticate transport and route requests
through this verifier before performing any protected action.
"""
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Callable

import jwt


class AuthorizationError(Exception):
    """Invalid identity or insufficient authorization; details stay internal."""


@dataclass(frozen=True)
class AuthorizationPolicy:
    service_issuer: str
    delegation_issuer: str
    audience: str
    allowed_service: str
    service_permission: str
    algorithms: tuple[str, ...] = ("RS256",)
    maximum_lifetime_seconds: int = 300

    def __post_init__(self) -> None:
        if not all((self.service_issuer, self.delegation_issuer, self.audience, self.allowed_service, self.service_permission)):
            raise ValueError("Authorization policy values must not be empty")
        if not self.algorithms or any(a not in {"RS256", "RS384", "RS512", "ES256", "ES384", "ES512"} for a in self.algorithms):
            raise ValueError("Only approved asymmetric algorithms are supported")
        if not 0 < self.maximum_lifetime_seconds <= 300:
            raise ValueError("Delegation lifetime must be between 1 and 300 seconds")


@dataclass(frozen=True)
class Principal:
    customer_id: str
    tenant_id: str | None
    service_id: str
    scopes: frozenset[str]
    request_id: str
    delegation_id: str
    operation: str | None = None


def _scopes(value: Any) -> frozenset[str]:
    if not isinstance(value, str):
        raise AuthorizationError("Invalid scope")
    return frozenset(value.split())


def _text(claims: dict[str, Any], key: str) -> str:
    value = claims.get(key)
    if not isinstance(value, str) or not value.strip() or value != value.strip():
        raise AuthorizationError("Invalid claim")
    return value


def authorize(service_token: str, delegation_token: str, request_id: str, required_scope: str,
              policy: AuthorizationPolicy, service_key: Callable[[str], Any],
              delegation_key: Callable[[str], Any]) -> Principal:
    """Validate both tokens and bind the delegation to the caller and request.

    Resolvers receive a key ID and must return only preconfigured trusted keys.
    Replay prevention for tool operations is a separate mandatory control.
    """
    try:
        def decode(token: str, issuer: str, resolver: Callable[[str], Any], required: list[str]) -> dict[str, Any]:
            header = jwt.get_unverified_header(token)
            kid = header.get("kid")
            if not isinstance(kid, str) or not kid or header.get("alg") not in policy.algorithms:
                raise AuthorizationError("Invalid token header")
            key = resolver(kid)
            if key is None:
                raise AuthorizationError("Unknown key")
            return jwt.decode(token, key, algorithms=list(policy.algorithms), issuer=issuer,
                              audience=policy.audience, options={"require": required})

        service = decode(service_token, policy.service_issuer, service_key, ["iss", "aud", "exp", "nbf", "azp", "scope"])
        delegated = decode(delegation_token, policy.delegation_issuer, delegation_key,
                           ["iss", "aud", "sub", "scope", "iat", "exp", "jti", "request_id", "azp"])
        caller = _text(service, "azp")
        if caller != policy.allowed_service or _text(delegated, "azp") != caller:
            raise AuthorizationError("Caller mismatch")
        if policy.service_permission not in _scopes(service["scope"]):
            raise AuthorizationError("Missing service permission")
        scopes = _scopes(delegated["scope"])
        if required_scope not in scopes:
            raise AuthorizationError("Missing delegated permission")
        issued, expires = delegated["iat"], delegated["exp"]
        if type(issued) is not int or type(expires) is not int or expires <= issued or expires - issued > policy.maximum_lifetime_seconds:
            raise AuthorizationError("Invalid delegation lifetime")
        if issued > int(datetime.now(timezone.utc).timestamp()):
            raise AuthorizationError("Future issuance")
        if _text(delegated, "request_id") != request_id:
            raise AuthorizationError("Request mismatch")
        tenant = delegated.get("tenant_id")
        if tenant is not None:
            tenant = _text(delegated, "tenant_id")
        operation = delegated.get("operation")
        if operation is not None:
            operation = _text(delegated, "operation")
        return Principal(_text(delegated, "sub"), tenant, caller, scopes, request_id, _text(delegated, "jti"), operation)
    except (jwt.PyJWTError, ValueError, TypeError, KeyError) as exc:
        raise AuthorizationError("Token validation failed") from exc
