"""The tools the model may *request*. Java runs them; Python never does.

This is the key trust boundary of the assistant. The model is untrusted
output: it can hallucinate a tool name or invent arguments, and prompt
injection can steer it. So:

1. The allowlist below is the only set of tools the model is ever offered.
2. Every requested call is re-validated here (name + typed arguments).
3. Java validates again and executes with the *customer's own* identity,
   so even a perfectly crafted call can only read that customer's data.
4. There are no write tools. Moving money stays a deliberate user action.
"""

from __future__ import annotations

import json
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, ValidationError

TransactionStatus = Literal["PENDING", "REVIEW", "SUCCESSFUL", "FAILED", "UNKNOWN", "REVERSED"]


class _Args(BaseModel):
    model_config = ConfigDict(extra="forbid")


class NoArgs(_Args):
    pass


class RecentTransactionsArgs(_Args):
    limit: int = Field(default=5, ge=1, le=10)
    status: TransactionStatus | None = None


class TransactionArgs(_Args):
    reference: str = Field(pattern=r"^[A-Za-z0-9_-]{8,100}$")


TOOLS: dict[str, tuple[str, type[_Args]]] = {
    "get_wallet_balance": ("Get the customer's NGN wallet balances: available, reserved and pending.", NoArgs),
    "list_recent_transactions": ("List the customer's most recent transactions, newest first, optionally filtered by status.", RecentTransactionsArgs),
    "get_transaction": ("Get one of the customer's transactions by its exact reference.", TransactionArgs),
}


def tool_definitions() -> list[dict]:
    """OpenAI-format function definitions, generated from the Pydantic models."""
    definitions = []
    for name, (description, model) in TOOLS.items():
        schema = model.model_json_schema()
        schema.pop("title", None)
        definitions.append({"type": "function", "function": {"name": name, "description": description, "parameters": schema}})
    return definitions


class InvalidToolCall(ValueError):
    pass


def validate_call(name: str, raw_arguments: str) -> dict:
    """Return validated arguments, or raise InvalidToolCall for anything off-list or malformed."""
    if name not in TOOLS:
        raise InvalidToolCall("Unknown tool")
    try:
        parsed = json.loads(raw_arguments or "{}")
        return TOOLS[name][1].model_validate(parsed).model_dump(exclude_none=True)
    except (ValueError, ValidationError) as exc:
        raise InvalidToolCall("Invalid tool arguments") from exc
