"""Provider request and completion models.

These are internal models, like a Java client DTO. The public HTTP contract
lives in `payflow_ai.chat.schemas` and copies only the fields callers may see.
"""

from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, Field


class ChatMessage(BaseModel):
    role: Literal["system", "user", "assistant"]
    content: str = Field(min_length=1)


class TokenUsage(BaseModel):
    input_tokens: int = Field(default=0, ge=0)
    output_tokens: int = Field(default=0, ge=0)
    total_tokens: int = Field(default=0, ge=0)
    available: bool = False


class Completion(BaseModel):
    content: str
    model: str
    usage: TokenUsage


class ToolCall(BaseModel):
    """A function the model asks the caller to run. `arguments` is the model's raw JSON text."""

    id: str
    name: str
    arguments: str


class ModelStep(BaseModel):
    """One tool-calling round: either text content, tool calls, or both."""

    content: str
    tool_calls: list[ToolCall]
    model: str
    usage: TokenUsage
