"""One step of the assistant loop.

Each call does: retrieve help passages -> ask the model -> return either
validated tool calls (for Java to run) or a final answer with checked
citations. Java repeats the call with tool results until it gets an answer.
"""

from __future__ import annotations

import json
import logging
import re

from payflow_ai.assistant.knowledge import KnowledgeBase
from payflow_ai.assistant.prompt import build_system_prompt
from payflow_ai.assistant.schemas import (
    AssistantText,
    AssistantToolCalls,
    Citation,
    Message,
    RequestedCall,
    ToolResult,
    TurnResponse,
    UserMessage,
)
from payflow_ai.assistant.tools import InvalidToolCall, tool_definitions, validate_call
from payflow_ai.errors import ApiError
from payflow_ai.llm.errors import LlmError, to_api_error

logger = logging.getLogger(__name__)

# A bound on the agent loop. After this many tool rounds in one turn the model
# is called without tools, which forces a text answer. Without a bound, a
# confused model could loop forever and spend tokens.
MAX_TOOL_ROUNDS = 3
MAX_ANSWER_CHARS = 4000
_CITATION = re.compile(r"\[kb:([a-z0-9-]+)\]")
_HYPHENS = str.maketrans({"\u2010": "-", "\u2011": "-"})


def _invalid(code: str) -> ApiError:
    return ApiError(code=code, message="The assistant could not answer this question.", status_code=502)


class AssistantService:
    def __init__(self, provider, knowledge: KnowledgeBase) -> None:
        self._provider = provider
        self._knowledge = knowledge

    async def turn(self, messages: list[Message]) -> TurnResponse:
        last_user = max(i for i, m in enumerate(messages) if isinstance(m, UserMessage))
        rounds = sum(isinstance(m, AssistantToolCalls) for m in messages[last_user:])
        passages = self._knowledge.search(messages[last_user].content)
        tools = tool_definitions() if rounds < MAX_TOOL_ROUNDS else None
        wire = [{"role": "system", "content": build_system_prompt(passages)}, *map(_to_wire, messages)]
        try:
            step = await self._provider.complete_with_tools(wire, tools)
        except LlmError as exc:
            raise to_api_error(exc) from exc

        if step.tool_calls:
            if tools is None:
                raise _invalid("ASSISTANT_LOOP_LIMIT")
            try:
                calls = [RequestedCall(id=c.id, name=c.name, arguments=validate_call(c.name, c.arguments)) for c in step.tool_calls]
            except (InvalidToolCall, ValueError) as exc:
                raise _invalid("ASSISTANT_INVALID_TOOL_CALL") from exc
            self._log("tool_calls", rounds, passages, step, tools=[c.name for c in calls])
            return TurnResponse(type="tool_calls", tool_calls=calls, model=step.model, usage=step.usage)

        # Models sometimes emit look-alike hyphens (U+2010, U+2011). They render the same,
        # but a copied reference like "fund\u2011Xy81" would no longer match. Normalise them.
        answer = step.content.strip().translate(_HYPHENS)
        if not answer or len(answer) > MAX_ANSWER_CHARS:
            raise _invalid("PROVIDER_ERROR")
        # Keep only citations to passages we actually supplied: a model can invent a marker.
        supplied = {p.id: p for p in passages}
        cited = dict.fromkeys(i for i in _CITATION.findall(answer) if i in supplied)
        citations = [Citation(id=i, title=supplied[i].title) for i in cited]
        self._log("answer", rounds, passages, step, citations=list(cited))
        return TurnResponse(type="answer", answer=answer, citations=citations, model=step.model, usage=step.usage)

    @staticmethod
    def _log(kind: str, rounds: int, passages, step, **extra) -> None:
        # Metadata only: never the question, tool results or answer text.
        logger.info(
            "assistant turn step",
            extra={
                "event": "assistant.step",
                "step_type": kind,
                "tool_rounds": rounds,
                "passages": [p.id for p in passages],
                "model": step.model,
                "input_tokens": step.usage.input_tokens,
                "output_tokens": step.usage.output_tokens,
                **extra,
            },
        )


def _to_wire(message: Message) -> dict:
    """Translate our contract into the OpenAI chat-completions message format."""
    if isinstance(message, UserMessage | AssistantText):
        return {"role": message.role, "content": message.content}
    if isinstance(message, AssistantToolCalls):
        return {
            "role": "assistant",
            "content": None,
            "tool_calls": [
                {"id": c.id, "type": "function", "function": {"name": c.name, "arguments": json.dumps(c.arguments)}}
                for c in message.tool_calls
            ],
        }
    assert isinstance(message, ToolResult)
    return {"role": "tool", "tool_call_id": message.tool_call_id, "content": message.content}
