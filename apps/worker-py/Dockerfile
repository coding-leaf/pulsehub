# syntax=docker/dockerfile:1

FROM python:3.11-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1

WORKDIR /app

RUN groupadd --system pulsehub \
    && useradd --system --gid pulsehub --create-home --home-dir /home/pulsehub --shell /usr/sbin/nologin pulsehub

COPY apps/worker-py/pyproject.toml ./
COPY apps/worker-py/src ./src

RUN pip install --no-cache-dir --upgrade pip \
    && pip install --no-cache-dir . \
    && chown -R pulsehub:pulsehub /app

USER pulsehub

HEALTHCHECK --interval=30s --timeout=10s --start-period=20s --retries=3 \
    CMD python -X utf8 -m pulsehub_worker.cli health >/dev/null 2>&1 || exit 1

CMD ["python", "-X", "utf8", "-m", "pulsehub_worker.cli", "consume"]
