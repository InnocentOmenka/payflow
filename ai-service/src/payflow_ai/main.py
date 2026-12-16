"""Application entrypoint.

`create_app` is the composition root, similar to a Spring `@SpringBootApplication`
class that wires beans by hand because this service is still small. Tests call
`create_app` with an explicit provider. The module does not build the default
app on import, so a test run does not read a developer API key into a live client.
"""

from __future__ import annotations

import logging
import asyncio
from contextlib import suppress
from contextlib import asynccontextmanager

import httpx
import uvicorn
from sqlalchemy import create_engine
from fastapi import FastAPI

from payflow_ai import __version__
from payflow_ai.chat.router import router as chat_router
from payflow_ai.config import Settings
from payflow_ai.errors import register_exception_handlers
from payflow_ai.health import router as health_router
from payflow_ai.llm.provider import LlmProvider, OpenAiCompatibleProvider, build_http_client
from payflow_ai.logging_config import configure_logging
from payflow_ai.middleware import CorrelationMiddleware, RequestSizeMiddleware
from payflow_ai.usage.router import router as usage_router
from payflow_ai.persistence.router import router as conversation_router
from payflow_ai.persistence.retention import run_cleanup
from payflow_ai.classification.router import router as classification_router
from payflow_ai.classification.service import HuggingFaceClassifier, LlmClassifier
from payflow_ai.documents.router import router as documents_router
from payflow_ai.assistant.router import router as assistant_router
from payflow_ai.assistant.knowledge import default_knowledge_base

logger = logging.getLogger(__name__)


def create_app(settings: Settings | None = None, provider: LlmProvider | None = None, classifier=None, embedding_provider=None) -> FastAPI:
    resolved = settings or Settings()

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        client: httpx.AsyncClient | None = None
        cleanup_task = None
        database_url = resolved.database_url.get_secret_value()
        if database_url:
            if not database_url.startswith("postgresql+psycopg://"):
                raise ValueError("Conversation storage requires PostgreSQL")
            app.state.database_engine = create_engine(database_url, pool_pre_ping=True)
            cleanup_task = asyncio.create_task(run_cleanup(app.state.database_engine, resolved.retention_cleanup_interval_seconds))
        if provider is None:
            client = build_http_client(resolved)
            app.state.provider = OpenAiCompatibleProvider(resolved, client)
        else:
            app.state.provider = provider
        if classifier is not None:
            app.state.classifier = classifier
        elif resolved.classification_provider == "huggingface":
            app.state.classifier = HuggingFaceClassifier(resolved.classification_model_path)
        elif resolved.classification_provider == "llm":
            app.state.classifier = LlmClassifier(app.state.provider)
        logger.info(
            "payflow ai starting",
            extra={
                "event": "app.starting",
                "environment": resolved.environment,
                "model": resolved.llm_model,
                "llm_host": resolved.llm_base_url.host or "",
            },
        )
        try:
            yield
        finally:
            if cleanup_task is not None:
                cleanup_task.cancel()
                with suppress(asyncio.CancelledError):
                    await cleanup_task
            if client is not None:
                await client.aclose()
            if getattr(app.state, "database_engine", None) is not None:
                app.state.database_engine.dispose()

    app = FastAPI(
        title="PayFlow AI",
        version=__version__,
        summary="Internal development assistant. This service has no financial authority.",
        docs_url=f"{resolved.api_prefix}/docs" if resolved.docs_enabled else None,
        redoc_url=None,
        openapi_url=f"{resolved.api_prefix}/openapi.json" if resolved.docs_enabled else None,
        lifespan=lifespan,
        debug=False,
    )
    app.state.settings = resolved
    app.state.embeddings = embedding_provider
    app.state.knowledge = default_knowledge_base()
    if provider is not None:
        app.state.provider = provider
    register_exception_handlers(app)
    app.include_router(health_router, prefix=resolved.api_prefix)
    app.include_router(chat_router, prefix=resolved.api_prefix)
    app.include_router(usage_router, prefix=resolved.api_prefix)
    app.include_router(conversation_router, prefix=resolved.api_prefix)
    app.include_router(classification_router, prefix=resolved.api_prefix)
    app.include_router(documents_router, prefix=resolved.api_prefix)
    app.include_router(assistant_router, prefix=resolved.api_prefix)
    # Added last, so correlation wraps request-size handling and the routes.
    app.add_middleware(RequestSizeMiddleware)
    app.add_middleware(CorrelationMiddleware)
    return app


def main() -> None:
    settings = Settings()
    configure_logging(settings.log_level)
    if not settings.loopback_only:
        logger.warning(
            "Binding outside loopback. This service has no authentication and must stay on a private network.",
            extra={"event": "security.non_loopback_bind", "host": settings.host},
        )
    uvicorn.run(
        create_app(settings),
        host=settings.host,
        port=settings.port,
        access_log=False,
        log_config=None,
    )
