"""Environment configuration.

This is the Python equivalent of a Spring `@ConfigurationProperties` class.
`pyproject.toml` declares the dependencies; values that change between
machines stay in the environment, the same way `application.yml` placeholders
stay out of Java source.
"""

from __future__ import annotations
from typing import Literal

from pydantic import AliasChoices, AnyHttpUrl, Field, SecretStr, field_serializer, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

# Developer-tier Groq model. llama-3.3-70b-versatile was shut down for
# developer accounts on 2026-08-16; this id remains configurable.
DEFAULT_MODEL = "openai/gpt-oss-20b"
DEFAULT_BASE_URL = "https://api.groq.com/openai/v1"


class Settings(BaseSettings):
    """Process configuration loaded from the environment and an optional `.env` file."""

    model_config = SettingsConfigDict(
        env_prefix="PAYFLOW_AI_",
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
        case_sensitive=False,
        env_ignore_empty=True,
        populate_by_name=True,
    )

    environment: str = "local"
    host: str = "127.0.0.1"
    port: int = Field(default=8095, ge=1, le=65535)
    log_level: str = "INFO"
    api_prefix: str = "/api/v1"
    database_url: SecretStr = Field(default=SecretStr(""), repr=False, exclude=True)
    auth_service_issuer: str = ""
    auth_delegation_issuer: str = ""
    auth_service_id: str = ""
    auth_service_permission: str = ""
    auth_service_jwks_path: str = ""
    auth_delegation_jwks_path: str = ""
    auth_delegation_max_seconds: int = Field(default=300, ge=1, le=300)
    retention_cleanup_interval_seconds: int = Field(default=3600, ge=60, le=86400)
    conversation_input_budget: int = Field(default=12000, ge=2048, le=100000)
    classification_confidence_threshold: float = Field(default=0.75, ge=0, le=1)
    classification_provider: Literal["disabled", "huggingface", "llm"] = "disabled"
    classification_model_path: str = ""
    # Shared secret the Java wallet service sends in X-Service-Token. Empty disables the assistant.
    assistant_service_token: SecretStr = Field(default=SecretStr(""), repr=False, exclude=True)
    # Explicit opt-in to send tool results (customer data) to the external LLM provider.
    assistant_allow_external_provider: bool = False

    llm_base_url: AnyHttpUrl = AnyHttpUrl(DEFAULT_BASE_URL)
    llm_model: str = DEFAULT_MODEL
    llm_api_key: SecretStr = Field(
        default=SecretStr(""),
        repr=False,
        validation_alias=AliasChoices("PAYFLOW_AI_LLM_API_KEY", "GROQ_API_KEY"),
    )
    llm_timeout_seconds: float = Field(default=20.0, gt=0, le=60)
    llm_max_output_tokens: int = Field(default=512, ge=1, le=4096)
    llm_temperature: float = Field(default=0.2, ge=0, le=2)

    @field_serializer("llm_api_key")
    def redact_api_key(self, value: SecretStr) -> str:
        return "**********" if value.get_secret_value() else ""

    @field_validator("environment", "host", "llm_model")
    @classmethod
    def strip_required_text(cls, value: str) -> str:
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("Value must not be blank.")
        return cleaned

    @field_validator("log_level")
    @classmethod
    def normalize_log_level(cls, value: str) -> str:
        level = value.strip().upper()
        if level not in {"DEBUG", "INFO", "WARNING", "ERROR", "CRITICAL"}:
            raise ValueError("Unsupported log level.")
        return level

    @field_validator("api_prefix")
    @classmethod
    def normalize_prefix(cls, value: str) -> str:
        prefix = value.strip()
        if not prefix.startswith("/") or prefix.endswith("/") or any(char.isspace() for char in prefix):
            raise ValueError("API prefix must start with '/' and must not end with '/'.")
        return prefix

    @field_validator("llm_api_key", mode="before")
    @classmethod
    def blank_key_is_empty(cls, value: object) -> str:
        if value is None:
            return ""
        if isinstance(value, SecretStr):
            return value.get_secret_value().strip()
        return str(value).strip()

    @field_validator("llm_base_url")
    @classmethod
    def reject_credentials_in_url(cls, value: AnyHttpUrl) -> AnyHttpUrl:
        if value.username or value.password:
            raise ValueError("LLM base URL must not contain credentials.")
        return value

    @field_validator("assistant_service_token")
    @classmethod
    def strong_service_token(cls, value: SecretStr) -> SecretStr:
        if value.get_secret_value() and len(value.get_secret_value()) < 32:
            raise ValueError("Assistant service token must be at least 32 characters.")
        return value

    @model_validator(mode="after")
    def production_requires_https(self) -> Settings:
        if self.environment.lower() == "production" and self.llm_base_url.scheme != "https":
            raise ValueError("Production LLM base URL must use https.")
        return self

    @property
    def docs_enabled(self) -> bool:
        return self.environment.lower() in {"local", "test", "development"}

    @property
    def loopback_only(self) -> bool:
        return self.host in {"127.0.0.1", "localhost", "::1"}
