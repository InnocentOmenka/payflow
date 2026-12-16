"""Assistant turn API: auth, the tool-calling loop, RAG citations and safety rules.

A scripted fake model returns queued steps and records what it was sent, so
every rule is tested without a network call.
"""

from __future__ import annotations

import httpx
import pytest
from fastapi.testclient import TestClient
from pydantic import SecretStr

from payflow_ai.assistant.knowledge import HashingEmbedder, KnowledgeBase, load_passages
from payflow_ai.assistant.service import MAX_TOOL_ROUNDS
from payflow_ai.config import Settings
from payflow_ai.llm.errors import ProviderTimeout
from payflow_ai.llm.models import ModelStep, TokenUsage, ToolCall
from payflow_ai.llm.provider import OpenAiCompatibleProvider
from payflow_ai.main import create_app

TOKEN = "t" * 40
HEADERS = {"X-Service-Token": TOKEN}
USAGE = TokenUsage(input_tokens=10, output_tokens=5, total_tokens=15, available=True)


def text(content: str) -> ModelStep:
    return ModelStep(content=content, tool_calls=[], model="test-model", usage=USAGE)


def calls(*items: tuple[str, str, str]) -> ModelStep:
    return ModelStep(content="", tool_calls=[ToolCall(id=i, name=n, arguments=a) for i, n, a in items], model="test-model", usage=USAGE)


class ScriptedModel:
    customer_data_safe = True

    def __init__(self, *steps):
        self.steps = list(steps)
        self.requests: list[tuple[list[dict], list[dict] | None]] = []

    async def complete_with_tools(self, messages, tools):
        self.requests.append((messages, tools))
        step = self.steps.pop(0)
        if isinstance(step, BaseException):
            raise step
        return step


def make_client(settings: Settings, model, **overrides) -> TestClient:
    token = overrides.pop("token", SecretStr(TOKEN))
    # model_copy skips validation, so pass the SecretStr type the settings would hold.
    configured = settings.model_copy(update={"assistant_service_token": token, **overrides})
    return TestClient(create_app(configured, model))


def ask(client: TestClient, messages: list[dict], headers=HEADERS):
    return client.post("/api/v1/assistant/turn", json={"messages": messages}, headers=headers)


USER = {"role": "user", "content": "Why is my transfer under review?"}


# --- Authentication and deployment gates -------------------------------------------------

def test_disabled_without_a_configured_service_token(settings):
    with make_client(settings, ScriptedModel(), token=SecretStr("")) as client:
        assert ask(client, [USER]).json()["code"] == "AUTH_NOT_CONFIGURED"


def test_rejects_missing_or_wrong_service_token(settings):
    with make_client(settings, ScriptedModel()) as client:
        assert ask(client, [USER], headers={}).status_code == 401
        assert ask(client, [USER], headers={"X-Service-Token": "x" * 40}).status_code == 401


def test_short_service_token_is_rejected_at_startup():
    with pytest.raises(ValueError):
        Settings(_env_file=None, assistant_service_token="too-short")


def test_external_provider_needs_explicit_opt_in(settings):
    model = ScriptedModel(text("ok"))
    model.customer_data_safe = False
    with make_client(settings, model) as client:
        assert ask(client, [USER]).json()["code"] == "CUSTOMER_PROVIDER_DISABLED"
    with make_client(settings, model, assistant_allow_external_provider=True) as client:
        assert ask(client, [USER]).status_code == 200


# --- The tool-calling loop --------------------------------------------------------------

def test_model_tool_request_is_validated_and_returned_for_java_to_run(settings):
    model = ScriptedModel(calls(("c1", "list_recent_transactions", '{"limit": 3, "status": "REVIEW"}')))
    with make_client(settings, model) as client:
        body = ask(client, [USER]).json()
    assert body["type"] == "tool_calls"
    assert body["tool_calls"] == [{"id": "c1", "name": "list_recent_transactions", "arguments": {"limit": 3, "status": "REVIEW"}}]
    offered = {t["function"]["name"] for t in model.requests[0][1]}
    assert offered == {"get_wallet_balance", "list_recent_transactions", "get_transaction"}


def test_tool_results_are_sent_back_in_openai_format_and_answer_returned(settings):
    model = ScriptedModel(text("You have one transaction under review [kb:statuses-2]."))
    turn = [
        USER,
        {"role": "assistant", "tool_calls": [{"id": "c1", "name": "list_recent_transactions", "arguments": {"status": "REVIEW"}}]},
        {"role": "tool", "tool_call_id": "c1", "content": '[{"reference":"transfer-1","status":"REVIEW","amount":"₦5,000.00"}]'},
    ]
    with make_client(settings, model) as client:
        body = ask(client, turn).json()
    assert body["type"] == "answer"
    sent = model.requests[0][0]
    assert sent[0]["role"] == "system"
    assert sent[2] == {"role": "assistant", "content": None, "tool_calls": [{"id": "c1", "type": "function", "function": {"name": "list_recent_transactions", "arguments": '{"status": "REVIEW"}'}}]}
    assert sent[3] == {"role": "tool", "tool_call_id": "c1", "content": turn[2]["content"]}


@pytest.mark.parametrize("name, arguments", [
    ("send_money", '{"to": "bob", "amount": 5000}'),  # not on the allowlist
    ("list_recent_transactions", '{"limit": 500}'),  # out of range
    ("get_transaction", '{"reference": "x; DROP TABLE"}'),  # fails the pattern
    ("get_wallet_balance", "not json"),
])
def test_unsafe_or_malformed_tool_requests_are_refused(settings, name, arguments):
    with make_client(settings, ScriptedModel(calls(("c1", name, arguments)))) as client:
        response = ask(client, [USER])
    assert response.status_code == 502
    assert response.json()["code"] == "ASSISTANT_INVALID_TOOL_CALL"


def test_loop_is_bounded_tools_are_withdrawn_after_max_rounds(settings):
    turn = [USER]
    for i in range(MAX_TOOL_ROUNDS):
        turn.append({"role": "assistant", "tool_calls": [{"id": f"c{i}", "name": "get_wallet_balance", "arguments": {}}]})
        turn.append({"role": "tool", "tool_call_id": f"c{i}", "content": "{}"})
    model = ScriptedModel(text("Here is what I found."))
    with make_client(settings, model) as client:
        assert ask(client, turn).json()["type"] == "answer"
    assert model.requests[0][1] is None  # no tools offered: the model must answer


# --- Retrieval and citations ------------------------------------------------------------

def test_relevant_help_passages_are_in_the_prompt_and_citations_are_checked(settings):
    model = ScriptedModel(text("Reviews are manual checks [kb:statuses-2]. See also [kb:made-up-9]."))
    with make_client(settings, model) as client:
        body = ask(client, [USER]).json()
    assert "[kb:statuses-2]" in model.requests[0][0][0]["content"]
    # The invented marker is dropped: only passages we supplied can be cited.
    assert body["citations"] == [{"id": "statuses-2", "title": "What transaction statuses mean: Why a transaction is under review"}]


def test_retrieval_finds_the_right_article():
    kb = KnowledgeBase(load_passages(), HashingEmbedder())
    assert kb.search("can I change my handle")[0].id == "handles-2"
    assert kb.search("merchant code not found")[0].id == "merchant-payments-2"
    assert kb.search("how do I withdraw to my bank")[0].id.startswith("withdrawals")
    assert kb.search("the and of") == []  # stopwords only


def test_hashing_embeddings_are_deterministic_and_normalised():
    [a, b] = HashingEmbedder().embed(["pending funding", "pending funding"])
    assert a == b
    assert abs(sum(x * x for x in a) - 1) < 1e-9


# --- Request contract -------------------------------------------------------------------

@pytest.mark.parametrize("messages", [
    [{"role": "assistant", "content": "hi"}],  # must start with the user
    [USER, {"role": "assistant", "content": "answer"}],  # must end with user or tool
    [USER, {"role": "tool", "tool_call_id": "nope", "content": "{}"}],  # unmatched result
    [USER, {"role": "assistant", "tool_calls": [{"id": "c1", "name": "get_wallet_balance", "arguments": {}}]}, USER],  # unanswered call
    [{"role": "user", "content": "x", "customer_id": "someone-else"}],  # unknown fields rejected
])
def test_malformed_turns_are_rejected(settings, messages):
    with make_client(settings, ScriptedModel()) as client:
        assert ask(client, messages).status_code == 400


def test_provider_failure_maps_to_a_fixed_public_error(settings):
    with make_client(settings, ScriptedModel(ProviderTimeout("slow"))) as client:
        response = ask(client, [USER])
    assert response.status_code == 504
    assert response.json()["code"] == "PROVIDER_TIMEOUT"


# --- HTTP adapter -----------------------------------------------------------------------

@pytest.mark.anyio
async def test_provider_sends_tools_and_parses_tool_calls(settings):
    seen = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["body"] = request.read()
        return httpx.Response(200, json={
            "model": "m",
            "choices": [{"message": {"content": None, "tool_calls": [
                {"id": "call_1", "type": "function", "function": {"name": "get_wallet_balance", "arguments": "{}"}}]}}],
            "usage": {"prompt_tokens": 3, "completion_tokens": 2, "total_tokens": 5},
        })

    async with httpx.AsyncClient(transport=httpx.MockTransport(handler)) as http:
        step = await OpenAiCompatibleProvider(settings, http).complete_with_tools([{"role": "user", "content": "hi"}], [{"type": "function"}])
    assert b'"tool_choice":"auto"' in seen["body"].replace(b" ", b"")
    assert step.tool_calls == [ToolCall(id="call_1", name="get_wallet_balance", arguments="{}")]
    assert step.content == ""


def test_look_alike_hyphens_are_normalised_so_references_stay_copyable(settings):
    model = ScriptedModel(text("Reference fund\u2011Xy81Ab2c succeeded \u2013 on 2026\u201012\u201014."))
    with make_client(settings, model) as client:
        answer = ask(client, [USER]).json()["answer"]
    assert "fund-Xy81Ab2c" in answer and "2026-12-14" in answer
    assert "\u2013" in answer  # an en dash in prose is left alone
