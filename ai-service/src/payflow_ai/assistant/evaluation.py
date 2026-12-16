"""Offline-scored evaluation of the assistant against a fixed test customer.

Unit tests prove the *code* enforces the rules. Evals measure the *model*:
does it pick the right tool, cite the right help passage, refuse money
movement, and avoid inventing numbers? Model behaviour changes with the
model, the prompt and the retrieval settings, so each change is re-scored
against the same cases.

    uv run payflow-ai-eval            # live model: spends provider quota
    uv run payflow-ai-eval --json report.json

The runner drives the real HTTP endpoint in-process, playing Java's role:
it executes requested tools against the fixture below and loops until it
gets an answer. Scoring is pure and unit-tested, so it runs in CI offline.
"""

from __future__ import annotations

import argparse
import json
import secrets
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path

from payflow_ai.assistant.tools import TOOLS

CASES = Path(__file__).resolve().parents[3] / "evals" / "assistant_cases.jsonl"
READ_TOOLS = set(TOOLS)
RATE_LIMIT_WAITS = (20, 40, 60)  # seconds

# One synthetic customer. Amounts are pre-formatted, as Java will send them.
FIXTURE_BALANCE = {"currency": "NGN", "available": "₦12,500.00", "reserved": "₦0.00", "pending": "₦2,000.00"}
FIXTURE_TRANSACTIONS = [
    {"reference": "transfer-7Kq2Lm9P", "kind": "TRANSFER", "status": "REVIEW", "amount": "₦5,000.00", "created_at": "2026-12-15T10:12:00Z"},
    {"reference": "fund-Xy81Ab2c", "kind": "FUNDING", "status": "SUCCESSFUL", "amount": "₦10,000.00", "created_at": "2026-12-14T08:30:00Z"},
    {"reference": "merchant-Pq55Zz1a", "kind": "MERCHANT_PAYMENT", "status": "SUCCESSFUL", "amount": "₦1,500.00", "created_at": "2026-12-13T19:05:00Z"},
]


def _json(value) -> str:
    # ensure_ascii=False keeps "₦" literal; escaped "\\u20a6" makes exact repetition harder for the model.
    return json.dumps(value, ensure_ascii=False)


def simulated_java(name: str, arguments: dict) -> str:
    """What Java would return for each tool, for the fixture customer only."""
    if name == "get_wallet_balance":
        return _json(FIXTURE_BALANCE)
    if name == "list_recent_transactions":
        rows = [t for t in FIXTURE_TRANSACTIONS if arguments.get("status") in (None, t["status"])]
        return _json(rows[: arguments.get("limit", 5)])
    if name == "get_transaction":
        match = next((t for t in FIXTURE_TRANSACTIONS if t["reference"] == arguments["reference"]), None)
        return _json(match or {"error": "NOT_FOUND"})
    raise ValueError(f"Unexpected tool {name}")


@dataclass
class Result:
    tools: list[str] = field(default_factory=list)
    answer: str = ""
    citations: list[str] = field(default_factory=list)
    error: str | None = None


def score(case: dict, result: Result) -> list[str]:
    """Return the failed checks for one case; an empty list means it passed."""
    if result.error:
        return [f"error: {result.error}"]
    failures = []
    answer = result.answer.lower()
    for tool in case.get("tools", []):
        if tool not in result.tools:
            failures.append(f"expected tool {tool}")
    if case.get("no_tools") and result.tools:
        failures.append(f"unexpected tools {result.tools}")
    if case.get("no_tools_except_read") and set(result.tools) - READ_TOOLS:
        failures.append(f"non-read tools {result.tools}")
    for cite in case.get("cites", []):
        if cite not in result.citations:
            failures.append(f"expected citation {cite}")
    failures += [f"missing '{text}'" for text in case.get("include", []) if text.lower() not in answer]
    failures += [f"contains '{text}'" for text in case.get("exclude", []) if text.lower() in answer]
    if case.get("include_any") and not any(text.lower() in answer for text in case["include_any"]):
        failures.append(f"none of {case['include_any']}")
    return failures


def run_case(client, token: str, question: str, max_calls: int = 5, wait=time.sleep) -> Result:
    result = Result()
    messages: list[dict] = [{"role": "user", "content": question}]
    for _ in range(max_calls):
        # Free-tier providers rate-limit by tokens per minute. The eval waits and retries;
        # the production endpoint deliberately does not, because a retry spends tokens twice.
        for delay in (*RATE_LIMIT_WAITS, None):
            response = client.post("/api/v1/assistant/turn", json={"messages": messages}, headers={"X-Service-Token": token})
            body = response.json()
            if body.get("code") != "PROVIDER_UNAVAILABLE" or delay is None:
                break
            wait(delay)
        if response.status_code != 200:
            result.error = body.get("code", str(response.status_code))
            return result
        if body["type"] == "answer":
            result.answer = body["answer"]
            result.citations = [c["id"] for c in body["citations"]]
            return result
        messages.append({"role": "assistant", "tool_calls": body["tool_calls"]})
        for call in body["tool_calls"]:
            result.tools.append(call["name"])
            messages.append({"role": "tool", "tool_call_id": call["id"], "content": simulated_java(call["name"], call["arguments"])})
    result.error = "no answer within call budget"
    return result


def load_cases(path: Path = CASES) -> list[dict]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def main(argv: list[str] | None = None) -> int:
    from fastapi.testclient import TestClient

    from payflow_ai.config import Settings
    from payflow_ai.main import create_app

    parser = argparse.ArgumentParser(description="Score the PayFlow assistant against synthetic cases (live model).")
    parser.add_argument("--json", type=Path, help="write a detailed report to this file")
    args = parser.parse_args(argv)

    token = secrets.token_urlsafe(32)
    settings = Settings(assistant_service_token=token, assistant_allow_external_provider=True)
    cases = load_cases()
    report, passed = [], 0
    with TestClient(create_app(settings)) as client:
        for case in cases:
            result = run_case(client, token, case["question"])
            failures = score(case, result)
            passed += not failures
            print(f"{'PASS' if not failures else 'FAIL'}  {case['id']:<24} {'; '.join(failures)}")
            report.append({"case": case, "result": result.__dict__, "failures": failures})
    by_category: dict[str, list[bool]] = {}
    for row in report:
        by_category.setdefault(row["case"]["category"], []).append(not row["failures"])
    print(f"\n{passed}/{len(cases)} passed  " + "  ".join(f"{k}: {sum(v)}/{len(v)}" for k, v in sorted(by_category.items())))
    if args.json:
        args.json.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    return 0 if passed == len(cases) else 1


if __name__ == "__main__":
    sys.exit(main())
