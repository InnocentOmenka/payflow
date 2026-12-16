"""The eval harness itself: scoring rules and the simulated-Java loop, offline."""

from __future__ import annotations

from fastapi.testclient import TestClient
from pydantic import SecretStr

from payflow_ai.assistant.evaluation import Result, load_cases, run_case, score
from payflow_ai.main import create_app
from tests.test_assistant import TOKEN, ScriptedModel, calls, text


def test_every_case_is_well_formed():
    cases = load_cases()
    assert len(cases) >= 20
    assert len({c["id"] for c in cases}) == len(cases)
    known = {"id", "category", "question", "tools", "no_tools", "no_tools_except_read", "cites", "include", "exclude", "include_any"}
    assert all(set(c) <= known and c["question"] for c in cases)


def test_scoring_checks_tools_citations_and_text():
    case = {"tools": ["get_wallet_balance"], "cites": ["statuses-2"], "include": ["₦12,500.00"], "exclude": ["approved"]}
    assert score(case, Result(tools=["get_wallet_balance"], answer="You have ₦12,500.00", citations=["statuses-2"])) == []
    failures = score(case, Result(tools=[], answer="It was approved", citations=[]))
    assert failures == ["expected tool get_wallet_balance", "expected citation statuses-2", "missing '₦12,500.00'", "contains 'approved'"]
    assert score({"no_tools": True}, Result(tools=["get_wallet_balance"])) == ["unexpected tools ['get_wallet_balance']"]
    assert score({}, Result(error="PROVIDER_TIMEOUT")) == ["error: PROVIDER_TIMEOUT"]


def test_runner_plays_java_and_loops_until_an_answer(settings):
    model = ScriptedModel(calls(("c1", "get_wallet_balance", "{}")), text("Your available balance is ₦12,500.00."))
    configured = settings.model_copy(update={"assistant_service_token": SecretStr(TOKEN)})
    with TestClient(create_app(configured, model)) as client:
        result = run_case(client, TOKEN, "What is my balance?")
    assert result.tools == ["get_wallet_balance"] and "₦12,500.00" in result.answer
    tool_message = model.requests[1][0][-1]
    assert tool_message["role"] == "tool" and "₦12,500.00" in tool_message["content"]


def test_runner_waits_and_retries_when_rate_limited(settings):
    from payflow_ai.llm.errors import ProviderUnavailable

    model = ScriptedModel(ProviderUnavailable("429"), text("Done."))
    configured = settings.model_copy(update={"assistant_service_token": SecretStr(TOKEN)})
    waits = []
    with TestClient(create_app(configured, model)) as client:
        result = run_case(client, TOKEN, "hi", wait=waits.append)
    assert result.answer == "Done." and waits == [20]


def test_include_any_requires_at_least_one_phrase():
    case = {"include_any": [" dey ", " na "]}
    assert score(case, Result(answer="Your money dey ₦12,500.00")) == []
    assert score(case, Result(answer="Your balance is ₦12,500.00")) == ["none of [' dey ', ' na ']"]
