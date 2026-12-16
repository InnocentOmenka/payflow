from __future__ import annotations

import json
import logging

from payflow_ai.correlation import bind_correlation_id, reset_correlation_id
from payflow_ai.logging_config import JsonFormatter, configure_logging


def test_formatter_emits_correlation_and_event_fields() -> None:
    token = bind_correlation_id("corr-test-01")
    try:
        logger = logging.getLogger("payflow_ai.test")
        record = logger.makeRecord(
            logger.name,
            logging.INFO,
            __file__,
            1,
            "hello",
            (),
            None,
            extra={"event": "unit.test"},
        )
        payload = json.loads(JsonFormatter().format(record))
    finally:
        reset_correlation_id(token)

    assert payload["message"] == "hello"
    assert payload["service"] == "payflow-ai"
    assert payload["correlation_id"] == "corr-test-01"
    assert payload["event"] == "unit.test"
    assert payload["level"] == "INFO"


def test_configure_logging_keeps_http_client_quiet() -> None:
    configure_logging("DEBUG")
    root = logging.getLogger()
    try:
        assert logging.getLogger("httpx").level == logging.WARNING
        assert logging.getLogger("httpcore").level == logging.WARNING
        assert any(handler.name == "payflow-ai-json" for handler in root.handlers)
    finally:
        logging.getLogger("httpx").setLevel(logging.NOTSET)
        logging.getLogger("httpcore").setLevel(logging.NOTSET)
        root.handlers = [handler for handler in root.handlers if handler.name != "payflow-ai-json"]
        root.setLevel(logging.WARNING)
