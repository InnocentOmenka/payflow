import asyncio
import json
from pathlib import Path

import pytest
from pydantic import ValidationError
from payflow_ai.classification.service import Classification, HuggingFaceClassifier, LlmClassifier, classify
from payflow_ai.llm.models import Completion, TokenUsage
from tests.fakes import ScriptedProvider


def test_structured_llm_and_escalation():
    provider = ScriptedProvider(Completion(content=json.dumps(dict(category="transfer", sentiment="negative", urgency="low", confidence=0.9)), model="fake", usage=TokenUsage()))
    result = asyncio.run(classify("This was an unauthorized transfer", LlmClassifier(provider)))
    assert result.category == "transfer"
    assert result.human_review_required and "sensitive" in result.escalation_reasons
    assert provider.messages[0].role == "system"


def test_low_confidence_and_invalid_output():
    class Fake:
        customer_data_safe = True
        async def classify(self, text):
            return Classification(category="other", sentiment="unknown", urgency="unknown", confidence=0.1)
    result = asyncio.run(classify("synthetic", Fake()))
    assert set(result.escalation_reasons) == {"unknown", "low_confidence"}
    with pytest.raises(ValidationError):
        Classification(category="invented", sentiment="neutral", urgency="low", confidence=4)


def test_huggingface_adapter_uses_local_models_only(tmp_path):
    def factory(task, **kwargs):
        assert kwargs["model_kwargs"]["local_files_only"] is True
        def fake(text, candidate_labels):
            return {"labels": [candidate_labels[0]], "scores": [0.9]}
        return fake
    result = asyncio.run(classify("synthetic", HuggingFaceClassifier(str(tmp_path), factory)))
    assert result.urgency == "unknown" and result.human_review_required


def test_synthetic_evaluation_fixture_is_structured():
    cases = json.loads(Path("tests/fixtures/complaints.json").read_text())
    assert len(cases) >= 3
    for case in cases:
        Classification(category=case["category"], sentiment=case["sentiment"], urgency="unknown", confidence=0.5)


def test_classification_api_requires_auth_and_returns_safe_result(settings):
    from fastapi.testclient import TestClient
    from payflow_ai.main import create_app
    from payflow_ai.classification.router import router
    from payflow_ai.security.authorization import Principal
    class Fake:
        customer_data_safe = True
        async def classify(self, text):
            return Classification(category="fraud", sentiment="negative", urgency="high", confidence=0.9)
    app = create_app(settings, ScriptedProvider(), Fake())
    route = next(route for route in router.routes if getattr(route, "path", "") == "/classifications/complaints")
    path = "/api/v1/classifications/complaints"
    with TestClient(app) as client:
        assert client.post(path, json={"text": "synthetic"}).status_code == 503
        app.dependency_overrides[route.dependant.dependencies[0].call] = lambda: Principal("a", None, "service", frozenset({"ai:classify"}), "request", "jti")
        response = client.post(path, json={"text": "synthetic"})
        assert response.status_code == 200
        assert response.json()["human_review_required"] is True
        assert set(response.json()["escalation_reasons"]) == {"sensitive", "high_urgency"}
