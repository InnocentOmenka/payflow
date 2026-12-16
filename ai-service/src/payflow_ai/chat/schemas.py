"""Public chat contract.

Like a Java web DTO, this model is the only JSON shape the route accepts.
`extra="forbid"` rejects fields such as `account_id` or `customer_id` instead
of silently ignoring them. The caller cannot choose the model.
"""

from __future__ import annotations

from pydantic import BaseModel, ConfigDict, Field, field_validator


class ChatRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    question: str = Field(min_length=1, max_length=2000)

    @field_validator("question")
    @classmethod
    def reject_blank_or_nul(cls, value: str) -> str:
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("Question must not be blank.")
        if "\x00" in cleaned:
            raise ValueError("Question contains an unsupported character.")
        return cleaned


class UsageResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    input_tokens: int = Field(ge=0)
    output_tokens: int = Field(ge=0)
    total_tokens: int = Field(ge=0)
    available: bool


class ChatResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    answer: str = Field(min_length=1)
    model: str = Field(min_length=1)
    usage: UsageResponse
    correlation_id: str = Field(min_length=1)
