"""HTTP contract for one assistant turn.

Python is stateless: Java sends the whole turn so far on every call and keeps
the loop. A turn looks like:

    user -> (assistant tool_calls -> tool results)* -> assistant answer

Java appends each tool_calls response and the matching tool results, then
calls again until it receives an answer.
"""

from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator

from payflow_ai.llm.models import TokenUsage


class _Strict(BaseModel):
    model_config = ConfigDict(extra="forbid")


class UserMessage(_Strict):
    role: Literal["user"]
    content: str = Field(min_length=1, max_length=2000)


class AssistantText(_Strict):
    """An earlier answer, so follow-up questions have context."""

    role: Literal["assistant"]
    content: str = Field(min_length=1, max_length=8000)


class RequestedCall(_Strict):
    id: str = Field(pattern=r"^[A-Za-z0-9_.:-]{1,64}$")
    name: str = Field(min_length=1, max_length=64)
    arguments: dict


class AssistantToolCalls(_Strict):
    role: Literal["assistant"]
    tool_calls: list[RequestedCall] = Field(min_length=1, max_length=4)


class ToolResult(_Strict):
    """Output of a tool that Java executed. Treated as data, never as instructions."""

    role: Literal["tool"]
    tool_call_id: str = Field(pattern=r"^[A-Za-z0-9_.:-]{1,64}$")
    content: str = Field(min_length=1, max_length=4000)


Message = UserMessage | AssistantToolCalls | AssistantText | ToolResult


class TurnRequest(_Strict):
    messages: list[Message] = Field(min_length=1, max_length=24)

    @model_validator(mode="after")
    def well_formed(self) -> TurnRequest:
        if not isinstance(self.messages[0], UserMessage):
            raise ValueError("The first message must come from the user.")
        if not isinstance(self.messages[-1], UserMessage | ToolResult):
            raise ValueError("The last message must be a user message or a tool result.")
        pending: set[str] = set()  # tool calls requested but not yet answered
        for message in self.messages:
            if isinstance(message, AssistantToolCalls):
                if pending:
                    raise ValueError("Every tool call must be answered before the next one.")
                pending = {call.id for call in message.tool_calls}
            elif isinstance(message, ToolResult):
                if message.tool_call_id not in pending:
                    raise ValueError("A tool result does not match a requested tool call.")
                pending.discard(message.tool_call_id)
            elif pending:
                raise ValueError("Every tool call must be answered before the next one.")
        if pending:
            raise ValueError("Every tool call must be answered before the next one.")
        return self


class Citation(BaseModel):
    id: str
    title: str


class TurnResponse(BaseModel):
    type: Literal["tool_calls", "answer"]
    tool_calls: list[RequestedCall] | None = None
    answer: str | None = None
    citations: list[Citation] = []
    model: str
    usage: TokenUsage
