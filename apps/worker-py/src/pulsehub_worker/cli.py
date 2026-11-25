"""CLI entry point for PulseHub Worker."""

from __future__ import annotations

import argparse
import json
from typing import Any, Sequence

from pulsehub_worker import __version__
from pulsehub_worker.config import WorkerSettings


def build_health_payload(settings: WorkerSettings) -> dict[str, Any]:
    """Build snake_case health status payload aligned with shared contracts."""
    return {
        "service": "pulsehub-worker",
        "status": "UP",
        "version": __version__,
        "env": settings.pulsehub_env,
        "nosql_mode": "mongodb+redis+qdrant",
        "proxy_configured": bool(settings.resolved_proxy_for_source(use_proxy=True)),
        "ai_daily_budget_usd": settings.ai_daily_budget_usd,
        "ai_daily_token_limit": settings.ai_daily_token_limit,
        "subpackages": ["connectors", "pipeline", "ai", "storage", "bus"],
    }


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="pulsehub-worker",
        description="PulseHub Data & AI Compute Worker CLI",
    )
    subparsers = parser.add_subparsers(dest="command", required=True)
    subparsers.add_parser("health", help="Print worker health status as JSON")
    subparsers.add_parser("run", help="Run worker loop (skeleton placeholder)")
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(list(argv) if argv is not None else None)
    settings = WorkerSettings()

    if args.command == "health":
        print(json.dumps(build_health_payload(settings), ensure_ascii=False))
        return 0

    if args.command == "run":
        print(
            json.dumps(
                {
                    "service": "pulsehub-worker",
                    "status": "NOT_IMPLEMENTED_PHASE_0",
                    "message": "Ingestion and AI pipeline will be implemented in M3-M4.",
                },
                ensure_ascii=False,
            )
        )
        return 0

    return 1


if __name__ == "__main__":
    raise SystemExit(main())
