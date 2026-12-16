"""Provider failures.

These messages stay inside the process. The HTTP layer maps them to a fixed
public sentence so an upstream body cannot become an API response.
"""


class LlmError(Exception):
    """Base class for provider failures."""


class ProviderNotConfigured(LlmError):
    """The API key or model configuration is incomplete."""


class ProviderTimeout(LlmError):
    """The provider did not answer before the configured deadline."""


class ProviderUnavailable(LlmError):
    """The network failed or the provider asked us to back off."""


class ProviderFailure(LlmError):
    """The provider answered with a body this service will not trust."""


def to_api_error(exc: LlmError):
    """Map a provider failure to a fixed public error. Upstream text never reaches the caller."""
    from payflow_ai.errors import ApiError

    if isinstance(exc, ProviderNotConfigured):
        return ApiError(code="LLM_NOT_CONFIGURED", message="The assistant is not configured.", status_code=503)
    if isinstance(exc, ProviderTimeout):
        return ApiError(code="PROVIDER_TIMEOUT", message="The assistant did not respond in time.", status_code=504)
    if isinstance(exc, ProviderUnavailable):
        return ApiError(code="PROVIDER_UNAVAILABLE", message="The assistant is temporarily unavailable.", status_code=503)
    return ApiError(code="PROVIDER_ERROR", message="The assistant could not answer this question.", status_code=502)
