"""Smoke tests for WorkerSettings and CLI health command."""

from __future__ import annotations

import json

from pulsehub_worker.bus import (
    STREAM_DLQ,
    STREAM_RADAR_MATCHES,
    STREAM_SUMMARY_COMPLETED,
    STREAM_SUMMARY_REQUESTS,
)
from pulsehub_worker.cli import main
from pulsehub_worker.config import WorkerSettings


def test_settings_defaults_and_proxy_isolation(monkeypatch) -> None:
    monkeypatch.setenv("OUTBOUND_PROXY_URL", "http://127.0.0.1:7890")
    monkeypatch.setenv("AI_DAILY_BUDGET_USD", "12.5")
    monkeypatch.setenv("PULSEHUB_LOG_LEVEL", "DEBUG")

    settings = WorkerSettings(_env_file=None)

    assert settings.mongodb_uri == "mongodb://127.0.0.1:27019/pulsehub"
    assert settings.redis_url == "redis://127.0.0.1:6381/0"
    assert settings.qdrant_url == "http://127.0.0.1:6335"
    assert settings.ai_daily_budget_usd == 12.5
    assert settings.worker_log_level == "DEBUG"
    assert settings.resolved_proxy_for_source(use_proxy=False) is None
    assert settings.resolved_proxy_for_source(use_proxy=True) == "http://127.0.0.1:7890"


def test_cli_health_outputs_valid_json(capsys, monkeypatch) -> None:
    monkeypatch.setenv("OUTBOUND_PROXY_URL", "   ")
    exit_code = main(["health"])
    captured = capsys.readouterr()

    assert exit_code == 0
    payload = json.loads(captured.out)
    assert payload["service"] == "pulsehub-worker"
    assert payload["status"] == "UP"
    assert payload["nosql_mode"] == "mongodb+redis+qdrant"
    assert payload["proxy_configured"] is False
    assert payload["subpackages"] == [
        "connectors",
        "pipeline",
        "ai",
        "storage",
        "bus",
    ]


def test_stream_topic_constants_match_contract() -> None:
    assert STREAM_SUMMARY_REQUESTS == "pulse:summary_requests"
    assert STREAM_SUMMARY_COMPLETED == "pulse:summary_completed"
    assert STREAM_RADAR_MATCHES == "pulse:radar_matches"
    assert STREAM_DLQ == "pulse:dlq"


def test_submodules_import_without_circular_dependency() -> None:
    import os
    import subprocess
    import sys
    from pathlib import Path

    src_dir = str(Path(__file__).resolve().parents[1] / "src")
    env = {**os.environ, "PYTHONPATH": src_dir}
    for target in (
        "pulsehub_worker.ai.safety",
        "pulsehub_worker.ai.summarizer",
        "pulsehub_worker.pipeline.runner",
        "pulsehub_worker.bus.streams",
    ):
        proc = subprocess.run(
            [sys.executable, "-c", f"import {target}"],
            capture_output=True,
            text=True,
            env=env,
            check=False,
        )
        assert proc.returncode == 0, f"Failed importing {target}: {proc.stderr}"
