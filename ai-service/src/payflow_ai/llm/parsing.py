"""Parse an OpenAI-compatible chat completion.

Groq's documented usage object uses `prompt_tokens`, `completion_tokens`, and
`total_tokens`. Some compatible servers use `input_tokens` and `output_tokens`.
Both are accepted. Counts that are missing become `available=false` rather than
a pretend zero that a later cost report could treat as free.
"""

from __future__ import annotations

from payflow_ai.llm.errors import ProviderFailure
from payflow_ai.llm.models import Completion, ModelStep, TokenUsage, ToolCall


def parse_completion(payload: object, fallback_model: str) -> Completion:
    message, model = _first_message(payload, fallback_model)
    return Completion(content=_content(message.get("content")), model=model, usage=_usage(payload.get("usage")))


def parse_tool_step(payload: object, fallback_model: str) -> ModelStep:
    """Parse a completion that may contain OpenAI-style `tool_calls` instead of text."""
    message, model = _first_message(payload, fallback_model)
    raw_calls = message.get("tool_calls") or []
    if not isinstance(raw_calls, list):
        raise ProviderFailure("Tool calls were not a list.")
    calls = []
    for raw in raw_calls:
        function = raw.get("function") if isinstance(raw, dict) else None
        if not isinstance(function, dict) or not all(
            isinstance(value, str) and value for value in (raw.get("id"), function.get("name"), function.get("arguments"))
        ):
            raise ProviderFailure("Tool call had an unsupported shape.")
        calls.append(ToolCall(id=raw["id"], name=function["name"], arguments=function["arguments"]))
    return ModelStep(content=_content(message.get("content")), tool_calls=calls, model=model, usage=_usage(payload.get("usage")))


def _first_message(payload: object, fallback_model: str) -> tuple[dict, str]:
    if not isinstance(payload, dict):
        raise ProviderFailure("Completion payload was not an object.")
    choices = payload.get("choices")
    if not isinstance(choices, list) or not choices:
        raise ProviderFailure("Completion payload did not contain a choice.")
    first = choices[0]
    if not isinstance(first, dict):
        raise ProviderFailure("Completion choice was not an object.")
    message = first.get("message")
    if not isinstance(message, dict):
        raise ProviderFailure("Completion choice did not contain a message.")
    model = payload.get("model")
    return message, model.strip() if isinstance(model, str) and model.strip() else fallback_model


def _content(content: object) -> str:
    if isinstance(content, str):
        return content
    if content is None:
        return ""
    if isinstance(content, list):
        parts: list[str] = []
        for item in content:
            if isinstance(item, str):
                parts.append(item)
            elif isinstance(item, dict) and isinstance(item.get("text"), str):
                parts.append(item["text"])
            else:
                raise ProviderFailure("Assistant content had an unsupported shape.")
        return "".join(parts)
    raise ProviderFailure("Assistant content had an unsupported shape.")


def _usage(raw: object) -> TokenUsage:
    if not isinstance(raw, dict):
        return TokenUsage()
    input_tokens = _count(raw, "prompt_tokens", "input_tokens")
    output_tokens = _count(raw, "completion_tokens", "output_tokens")
    total_tokens = _count(raw, "total_tokens")
    if input_tokens is None and output_tokens is None and total_tokens is None:
        return TokenUsage()
    resolved_input = input_tokens or 0
    resolved_output = output_tokens or 0
    resolved_total = total_tokens if total_tokens is not None else resolved_input + resolved_output
    return TokenUsage(
        input_tokens=resolved_input,
        output_tokens=resolved_output,
        total_tokens=resolved_total,
        available=True,
    )


def _count(raw: dict[str, object], *keys: str) -> int | None:
    for key in keys:
        if key not in raw or raw[key] is None:
            continue
        value = raw[key]
        # bool is a subclass of int; True would otherwise become 1 token.
        if isinstance(value, bool) or not isinstance(value, int):
            raise ProviderFailure("Token usage was not an integer.")
        if value < 0:
            raise ProviderFailure("Token usage was negative.")
        return value
    return None
