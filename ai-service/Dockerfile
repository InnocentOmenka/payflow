# syntax=docker/dockerfile:1

# Private-network image for local and cluster use. Do not publish port 8095.
# python:3.12-slim is a multi-architecture manifest (linux/amd64 and linux/arm64).

FROM python:3.12-slim AS runtime

COPY --from=ghcr.io/astral-sh/uv:0.13.12 /uv /usr/local/bin/uv

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    UV_COMPILE_BYTECODE=1 \
    UV_LINK_MODE=copy \
    UV_NO_SYNC=1 \
    UV_PROJECT_ENVIRONMENT=/app/.venv \
    PATH="/app/.venv/bin:${PATH}" \
    PAYFLOW_AI_ENVIRONMENT=local \
    PAYFLOW_AI_HOST=0.0.0.0 \
    PAYFLOW_AI_PORT=8095

WORKDIR /app

RUN groupadd --gid 10001 payflow \
    && useradd --uid 10001 --gid payflow --home-dir /app --shell /usr/sbin/nologin payflow

COPY pyproject.toml uv.lock README.md ./
COPY src ./src

RUN uv sync --frozen --no-dev --no-cache \
    && chown -R payflow:payflow /app

USER 10001:10001
EXPOSE 8095

HEALTHCHECK --interval=30s --timeout=3s --start-period=15s --retries=3 \
    CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8095/api/v1/health')"]

# 0.0.0.0 is required inside a container. Publish the port only on a private network.
CMD ["payflow-ai"]
