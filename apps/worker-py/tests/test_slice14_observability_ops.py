"""Offline unit tests for Slice 14: heartbeats, deep health, hydrate ops, prune-stale, and TTLs."""

from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone
from typing import Any

import pytest

from fakes import make_fake_stores
from pulsehub_worker import cli
from pulsehub_worker.bus import (
    STREAM_OPS_COMMANDS,
    WORKER_HEARTBEAT_KEY_PREFIX,
    WORKER_HEARTBEAT_TTL_SECONDS,
    StreamEnvelope,
    consume_ops_commands,
    consume_worker_streams,
    publish_event,
    write_worker_heartbeat,
)
from pulsehub_worker.config import WorkerSettings
from pulsehub_worker.pipeline.ops_handler import handle_ops_command
from pulsehub_worker.storage import (
    DELIVERY_LOGS_TTL_SECONDS,
    QUOTA_USAGE_TTL_SECONDS,
)


def test_ensure_indexes_creates_slice14_delivery_and_quota_ttls() -> None:
    assert DELIVERY_LOGS_TTL_SECONDS == 90 * 86400 == 7_776_000
    assert QUOTA_USAGE_TTL_SECONDS == 180 * 86400 == 15_552_000

    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    stores.ensure_indexes_and_seeds()

    delivery_by_name = {idx["name"]: idx for idx in stores.delivery_logs.indexes}
    assert "ttl_created_at" in delivery_by_name
    assert delivery_by_name["ttl_created_at"]["keys"] == [("created_at", 1)]
    assert delivery_by_name["ttl_created_at"]["expireAfterSeconds"] == 7_776_000

    quota_by_name = {idx["name"]: idx for idx in stores.quota_usage.indexes}
    assert "ttl_updated_at" in quota_by_name
    assert quota_by_name["ttl_updated_at"]["keys"] == [("updated_at", 1)]
    assert quota_by_name["ttl_updated_at"]["expireAfterSeconds"] == 15_552_000


def test_worker_heartbeat_helper_and_loops(monkeypatch: pytest.MonkeyPatch, capsys) -> None:
    stores = make_fake_stores()

    assert write_worker_heartbeat(stores.redis, "consumer", consumer_name="worker-a") is True
    assert write_worker_heartbeat(stores.redis, "scheduler") is True

    consumer_key = f"{WORKER_HEARTBEAT_KEY_PREFIX}consumer"
    scheduler_key = f"{WORKER_HEARTBEAT_KEY_PREFIX}scheduler"
    assert stores.redis.ttls[consumer_key] == WORKER_HEARTBEAT_TTL_SECONDS == 90
    assert stores.redis.ttls[scheduler_key] == 90

    consumer_hb = json.loads(stores.redis.get(consumer_key))
    assert consumer_hb["role"] == "consumer"
    assert consumer_hb["consumer"] == "worker-a"
    assert consumer_hb["status"] == "UP"
    assert isinstance(consumer_hb["pid"], int)
    assert consumer_hb["version"]
    assert consumer_hb["updated_at"].endswith("Z")

    scheduler_hb = json.loads(stores.redis.get(scheduler_key))
    assert scheduler_hb["role"] == "scheduler"
    assert scheduler_hb["consumer"] == "scheduler"
    assert scheduler_hb["status"] == "UP"

    # Graceful error handling when Redis fails
    class _BrokenRedis:
        def set(self, *args: Any, **kwargs: Any) -> Any:
            raise RuntimeError("redis down")

    assert write_worker_heartbeat(_BrokenRedis(), "consumer") is False

    # consume_worker_streams writes consumer heartbeat on first tick
    stores2 = make_fake_stores()
    consume_worker_streams(
        stores2,
        llm=object(),
        consumer_name="worker-loop-1",
        max_iterations=1,
        block_ms=0,
    )
    hb_loop = json.loads(stores2.redis.get(consumer_key))
    assert hb_loop["role"] == "consumer"
    assert hb_loop["consumer"] == "worker-loop-1"
    assert stores2.redis.ttls[consumer_key] == 90

    # _run_scheduler_loop writes scheduler heartbeat
    stores3 = make_fake_stores()
    monkeypatch.setattr(
        "pulsehub_worker.pipeline.runner.run_pipeline_once",
        lambda *a, **kw: type(
            "R",
            (),
            {"run_id": "r1", "status": "succeeded", "articles_fetched": 0, "articles_new": 0},
        )(),
    )
    rc = cli._run_scheduler_loop(
        stores3,
        WorkerSettings(_env_file=None),
        interval_seconds=0,
        max_runs=1,
    )
    assert rc == 0
    capsys.readouterr()
    hb_sched = json.loads(stores3.redis.get(scheduler_key))
    assert hb_sched["role"] == "scheduler"
    assert stores3.redis.ttls[scheduler_key] == 90


def test_cli_health_default_offline_and_deep_probe_up_and_down(
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    # Default health must NOT touch StorageContext.from_settings
    def _must_not_connect(cls: Any, _settings: Any) -> Any:
        raise AssertionError("default health must remain offline")

    monkeypatch.setattr(
        "pulsehub_worker.storage.stores.StorageContext.from_settings",
        classmethod(_must_not_connect),
    )
    rc_offline = cli.main(["health"])
    assert rc_offline == 0
    offline_payload = json.loads(capsys.readouterr().out)
    assert offline_payload["status"] == "UP"
    assert "dependencies" not in offline_payload

    # --deep with all dependencies healthy -> status UP, exit 0
    stores = make_fake_stores()
    monkeypatch.setattr(
        "pulsehub_worker.storage.stores.StorageContext.from_settings",
        classmethod(lambda cls, _settings: stores),
    )
    rc_deep_up = cli.main(["health", "--deep"])
    assert rc_deep_up == 0
    deep_up = json.loads(capsys.readouterr().out)
    assert deep_up["status"] == "UP"
    assert deep_up["dependencies"] == {"mongo": "UP", "redis": "UP", "qdrant": "UP"}

    # --deep with Redis & Qdrant failing -> status DEGRADED, exit 1
    stores.redis.fail_ping = True
    stores.qdrant.fail_ping = True
    rc_deep_down = cli.main(["health", "--deep"])
    assert rc_deep_down == 1
    deep_down = json.loads(capsys.readouterr().out)
    assert deep_down["status"] == "DEGRADED"
    assert deep_down["dependencies"] == {"mongo": "UP", "redis": "DOWN", "qdrant": "DOWN"}

    # --deep with Mongo failing -> status DEGRADED, exit 1
    stores.redis.fail_ping = False
    stores.qdrant.fail_ping = False
    stores.mongo_db.fail_ping = True
    rc_mongo_down = cli.main(["health", "--deep"])
    assert rc_mongo_down == 1
    mongo_down = json.loads(capsys.readouterr().out)
    assert mongo_down["status"] == "DEGRADED"
    assert mongo_down["dependencies"] == {"mongo": "DOWN", "redis": "UP", "qdrant": "UP"}


def test_ops_command_content_hydrate_short_articles_clamps_and_executes(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    stores = make_fake_stores()
    settings = WorkerSettings(_env_file=None)
    recorded_calls: list[dict[str, Any]] = []

    def _fake_hydrate(
        s: Any,
        st: WorkerSettings,
        *,
        limit: int = 50,
        source_id: str | None = None,
        dry_run: bool = False,
    ) -> dict[str, Any]:
        recorded_calls.append({"limit": limit, "source_id": source_id, "dry_run": dry_run})
        return {
            "command": "hydrate-short-articles",
            "scanned": limit,
            "updated": 3,
            "skipped": 1,
            "failed": 0,
            "dry_run": dry_run,
        }

    monkeypatch.setattr(cli, "hydrate_short_articles", _fake_hydrate)

    # Clamp > 200 to 200 and pass trimmed source_id
    env_high = StreamEnvelope.create(
        "content.hydrate_short_articles",
        {
            "command_id": "cmd_hyd_1",
            "limit": 999,
            "source_id": " infoq_cn ",
            "operator_id": "usr_admin",
        },
        producer="api-java",
        schema_version="1.0",
    )
    res_high = handle_ops_command(stores, settings, env_high)
    assert res_high == {
        "handled": True,
        "event_type": "content.hydrate_short_articles",
        "command_id": "cmd_hyd_1",
        "command": "hydrate-short-articles",
        "scanned": 200,
        "updated": 3,
        "skipped": 1,
        "failed": 0,
        "dry_run": False,
    }

    # Clamp < 1 to 1, blank source_id -> None
    env_low = StreamEnvelope.create(
        "content.hydrate_short_articles",
        {"command_id": "cmd_hyd_2", "limit": 0, "source_id": "   "},
        producer="api-java",
        schema_version="1.0",
    )
    res_low = handle_ops_command(stores, settings, env_low)
    assert res_low["scanned"] == 1

    # Default limit=50 when omitted, consumed via Redis Stream
    publish_event(
        stores.redis,
        STREAM_OPS_COMMANDS,
        StreamEnvelope.create(
            "content.hydrate_short_articles",
            {"command_id": "cmd_hyd_stream", "operator_id": "usr_admin"},
            producer="api-java",
            schema_version="1.0",
        ),
    )
    stats = consume_ops_commands(stores, settings, max_iterations=1, block_ms=0)
    assert stats.acked == 1
    assert stats.dlq_routed == 0

    assert recorded_calls == [
        {"limit": 200, "source_id": "infoq_cn", "dry_run": False},
        {"limit": 1, "source_id": None, "dry_run": False},
        {"limit": 50, "source_id": None, "dry_run": False},
    ]


def test_prune_stale_dry_run_protects_active_radars_and_enforces_min_days(
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    stores = make_fake_stores()
    stores.ensure_indexes_and_seeds()
    now = datetime.now(timezone.utc)
    stale_ts = now - timedelta(days=120)
    fresh_ts = now - timedelta(days=5)

    # Active radar protecting evt_protected; disabled radar does NOT protect evt_stale_unprotected
    stores.radar_rules.insert_one(
        {"radar_id": "rad_active", "enabled": True, "origin_cluster_id": "evt_protected"}
    )
    stores.radar_rules.insert_one(
        {"radar_id": "rad_disabled", "enabled": False, "origin_cluster_id": "evt_stale_1"}
    )

    for cid, ts, art_id, pid in (
        ("evt_stale_1", stale_ts, "art_stale_1", 5001),
        ("evt_protected", stale_ts, "art_protected", 5002),
        ("evt_fresh_1", fresh_ts, "art_fresh_1", 5003),
    ):
        stores.event_clusters.insert_one({"cluster_id": cid, "last_active_at": ts})
        stores.events.insert_one({"event_id": cid, "cluster_id": cid, "updated_at": ts})
        stores.raw_articles.insert_one(
            {
                "article_id": art_id,
                "cluster_id": cid,
                "fetched_at": ts,
                "qdrant_point_id": pid,
            }
        )
        stores.qdrant.upsert(
            stores.qdrant_collection,
            [{"id": pid, "vector": [1.0, 0.0], "payload": {"cluster_id": cid}}],
        )

    monkeypatch.setattr(
        "pulsehub_worker.storage.stores.StorageContext.from_settings",
        classmethod(lambda cls, _settings: stores),
    )

    # Guard: days < 7 rejected both in CLI and function
    rc_bad = cli.main(["prune-stale", "--days", "6"])
    assert rc_bad != 0
    capsys.readouterr()
    with pytest.raises(ValueError, match="days >= 7"):
        cli.prune_stale_data(stores, days=6)

    # Dry-run reports counts without deleting anything
    rc_dry = cli.main(["prune-stale", "--days", "90", "--dry-run"])
    assert rc_dry == 0
    dry_report = json.loads(capsys.readouterr().out)
    assert dry_report == {
        "command": "prune-stale",
        "days": 90,
        "dry_run": True,
        "protected_clusters": 1,
        "clusters_pruned": 1,
        "events_pruned": 1,
        "articles_pruned": 1,
        "qdrant_points_pruned": 1,
    }
    assert len(stores.event_clusters.docs) == 3
    assert len(stores.events.docs) == 3
    assert len(stores.raw_articles.docs) == 3
    assert set(stores.qdrant.points[stores.qdrant_collection].keys()) == {5001, 5002, 5003}

    # Real run deletes only evt_stale_1 and its article/vector; keeps evt_protected and evt_fresh_1
    rc_real = cli.main(["prune-stale", "--days", "90"])
    assert rc_real == 0
    real_report = json.loads(capsys.readouterr().out)
    assert real_report == {
        "command": "prune-stale",
        "days": 90,
        "dry_run": False,
        "protected_clusters": 1,
        "clusters_pruned": 1,
        "events_pruned": 1,
        "articles_pruned": 1,
        "qdrant_points_pruned": 1,
    }
    assert {d["cluster_id"] for d in stores.event_clusters.docs} == {"evt_protected", "evt_fresh_1"}
    assert {d["event_id"] for d in stores.events.docs} == {"evt_protected", "evt_fresh_1"}
    assert {d["article_id"] for d in stores.raw_articles.docs} == {"art_protected", "art_fresh_1"}
    assert set(stores.qdrant.points[stores.qdrant_collection].keys()) == {5002, 5003}
