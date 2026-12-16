from datetime import datetime, timezone

import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric import rsa

from payflow_ai.security.authorization import AuthorizationError, AuthorizationPolicy, authorize


@pytest.fixture
def credentials():
    service_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    delegated_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    now = int(datetime.now(timezone.utc).timestamp())
    service = dict(iss="keycloak", aud="payflow-ai-api", exp=now + 60, nbf=now - 1, azp="facade", scope="ai:invoke")
    delegation = dict(iss="java", aud="payflow-ai-api", sub="customer-a", tenant_id="tenant-a", scope="ai:chat", iat=now, exp=now + 60, jti="nonce", request_id="request-1", azp="facade")
    policy = AuthorizationPolicy("keycloak", "java", "payflow-ai-api", "facade", "ai:invoke")
    return service_key, delegated_key, service, delegation, policy


def verify(data, *, request_id="request-1", scope="ai:chat"):
    service_key, delegated_key, service, delegation, policy = data
    token1 = jwt.encode(service, service_key, algorithm="RS256", headers={"kid": "service"})
    token2 = jwt.encode(delegation, delegated_key, algorithm="RS256", headers={"kid": "delegation"})
    return authorize(token1, token2, request_id, scope, policy,
                     lambda kid: service_key.public_key() if kid == "service" else None,
                     lambda kid: delegated_key.public_key() if kid == "delegation" else None)


def test_verified_identity(credentials):
    principal = verify(credentials)
    assert (principal.customer_id, principal.tenant_id) == ("customer-a", "tenant-a")


@pytest.mark.parametrize("mutation", ["aud", "caller", "request", "expiry", "lifetime", "scope", "signature"])
def test_invalid_authorization_is_rejected(credentials, mutation):
    service_key, delegated_key, service, delegation, policy = credentials
    if mutation == "aud": delegation["aud"] = "other"
    if mutation == "caller": delegation["azp"] = "other"
    if mutation == "request": delegation["request_id"] = "other"
    if mutation == "expiry": delegation["exp"] = delegation["iat"] - 1
    if mutation == "lifetime": delegation["exp"] = delegation["iat"] + 301
    if mutation == "scope": delegation["scope"] = "ai:other"
    if mutation == "signature":
        wrong_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        credentials = (service_key, wrong_key, service, delegation, policy)
        token1 = jwt.encode(service, service_key, algorithm="RS256", headers={"kid": "service"})
        token2 = jwt.encode(delegation, wrong_key, algorithm="RS256", headers={"kid": "delegation"})
        with pytest.raises(AuthorizationError):
            authorize(token1, token2, "request-1", "ai:chat", policy, lambda _: service_key.public_key(), lambda _: delegated_key.public_key())
        return
    with pytest.raises(AuthorizationError): verify(credentials)


def test_rejects_symmetric_algorithms():
    with pytest.raises(ValueError):
        AuthorizationPolicy("a", "b", "c", "d", "e", algorithms=("HS256",))
