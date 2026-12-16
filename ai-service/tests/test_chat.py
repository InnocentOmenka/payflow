from __future__ import annotations

from fastapi.testclient import TestClient

from payflow_ai.chat.prompt import SYSTEM_PROMPT
from tests.fakes import ScriptedProvider


def test_mocked_answer_and_token_usage(client: TestClient, provider: ScriptedProvider) -> None:
    response = client.post(
        "/api/v1/chat",
        json={"question": "What is a PayFlow wallet?"},
        headers={"X-Correlation-ID": "chat-corr-0001"},
    )

    assert response.status_code == 200
    assert response.headers["x-correlation-id"] == "chat-corr-0001"
    assert response.json() == {
        "answer": "A PayFlow wallet holds value you can transfer. I cannot see any account.",
        "model": "test-model",
        "usage": {
            "input_tokens": 11,
            "output_tokens": 4,
            "total_tokens": 15,
            "available": True,
        },
        "correlation_id": "chat-corr-0001",
    }
    assert provider.messages is not None
    assert [message.role for message in provider.messages] == ["system", "user"]
    assert provider.messages[0].content == SYSTEM_PROMPT
    assert "balances" in provider.messages[0].content
    assert "Guardian" in provider.messages[0].content
    assert provider.messages[1].content == "What is a PayFlow wallet?"


def test_trims_question_before_sending(client: TestClient, provider: ScriptedProvider) -> None:
    response = client.post("/api/v1/chat", json={"question": "  How do transfers work?  "})

    assert response.status_code == 200
    assert provider.messages is not None
    assert provider.messages[1].content == "How do transfers work?"


def test_rejects_blank_question(client: TestClient) -> None:
    response = client.post("/api/v1/chat", json={"question": "   "})

    assert response.status_code == 400
    body = response.json()
    assert body["code"] == "INVALID_REQUEST"
    assert body["details"][0]["field"] == "question"
    assert "blank" in body["details"][0]["message"]


def test_rejects_missing_question(client: TestClient) -> None:
    response = client.post("/api/v1/chat", json={})

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_REQUEST"
    assert response.json()["details"][0]["field"] == "question"


def test_rejects_question_over_2000_characters_without_echoing_it(client: TestClient) -> None:
    leaked = "LEAKME" + ("x" * 2000)
    response = client.post("/api/v1/chat", json={"question": leaked})

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_REQUEST"
    assert "LEAKME" not in response.text


def test_rejects_unexpected_fields_without_echoing_them(client: TestClient) -> None:
    response = client.post(
        "/api/v1/chat",
        json={"question": "What is a wallet?", "account_id": "acct-secret-77", "model": "other-model"},
    )

    assert response.status_code == 400
    body = response.json()
    assert body["code"] == "INVALID_REQUEST"
    fields = {item["field"] for item in body["details"]}
    assert "account_id" in fields
    assert "model" in fields
    assert "acct-secret-77" not in response.text
    assert "other-model" not in response.text


def test_rejects_non_json_body(client: TestClient) -> None:
    response = client.post(
        "/api/v1/chat",
        content=b"not-json",
        headers={"content-type": "application/json"},
    )

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_REQUEST"


def test_openapi_documents_chat(client: TestClient) -> None:
    response = client.get("/api/v1/openapi.json")

    assert response.status_code == 200
    paths = response.json()["paths"]
    assert "/api/v1/chat" in paths
    assert "/api/v1/health" in paths
    assert "/api/v1/ready" in paths
