"""MongoDB adapter unifying idempotent indexes, radar queries, and safe passed-corpus lookups."""

from __future__ import annotations

import logging
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Any

from pulsehub_worker.utils.time import ensure_utc, utc_now

logger = logging.getLogger(__name__)

PIPELINE_RUNS_TTL_SECONDS = 90 * 86400
HEAT_TIMESERIES_TTL_SECONDS = 30 * 86400
RADAR_DIGESTS_TTL_SECONDS = 90 * 86400
QA_LOGS_TTL_SECONDS = 30 * 86400
ADMIN_AUDIT_LOGS_TTL_SECONDS = 180 * 86400
DELIVERY_LOGS_TTL_SECONDS = 90 * 86400
QUOTA_USAGE_TTL_SECONDS = 180 * 86400


def _safe_create_index(
    collection: Any,
    keys: list[tuple[str, int]],
    *,
    name: str,
    **kwargs: Any,
) -> None:
    """Create a MongoDB index idempotently, tolerating pre-existing equivalent indexes."""
    if hasattr(collection, "index_information"):
        try:
            existing = collection.index_information()
            if name in existing:
                return
            key_spec = list(keys)
            for info in existing.values():
                if list(info.get("key") or []) == key_spec:
                    return
        except Exception as exc:
            logger.debug("index_information lookup failed for %s: %s", name, exc)

    try:
        collection.create_index(keys, name=name, **kwargs)
    except Exception as exc:
        msg = str(exc)
        code = getattr(exc, "code", None)
        if code in (85, 86) or any(
            token in msg
            for token in ("IndexOptionsConflict", "IndexKeySpecsConflict", "already exists")
        ):
            logger.warning("Skipping conflicting pre-existing index %s: %s", name, exc)
            return
        raise


@dataclass
class MongoStore:
    """MongoDB adapter for unified index initialization, radar rules, and safe event/article queries."""

    db: Any

    def ensure_indexes(self) -> None:
        """Idempotently create all MongoDB collection indexes aligned with contracts/mongodb-schema.md."""
        # Core channels / sources / articles / clusters / events / pipeline runs / AI budget
        channels = self.db["channels"]
        _safe_create_index(channels, [("channel_key", 1)], name="uk_channel_key", unique=True)
        _safe_create_index(channels, [("enabled", 1), ("sort_order", 1)], name="idx_enabled_sort")

        sources = self.db["sources"]
        _safe_create_index(sources, [("source_id", 1)], name="uk_source_id", unique=True)
        _safe_create_index(sources, [("enabled", 1), ("region", 1)], name="idx_enabled_region")

        raw_articles = self.db["raw_articles"]
        _safe_create_index(raw_articles, [("fingerprint", 1)], name="uk_fingerprint", unique=True)
        _safe_create_index(raw_articles, [("article_id", 1)], name="uk_article_id", unique=True)
        _safe_create_index(
            raw_articles, [("cluster_id", 1), ("safety_status", 1)], name="idx_cluster_safety"
        )
        _safe_create_index(
            raw_articles, [("qdrant_indexed", 1), ("published_at", -1)], name="idx_qdrant_pub"
        )

        event_clusters = self.db["event_clusters"]
        _safe_create_index(event_clusters, [("cluster_id", 1)], name="uk_cluster_id", unique=True)
        _safe_create_index(
            event_clusters,
            [("safety_status", 1), ("channel_key", 1), ("last_active_at", -1)],
            name="idx_channel_active",
        )
        _safe_create_index(
            event_clusters,
            [("safety_status", 1), ("heat_score", -1)],
            name="idx_safety_heat",
        )

        events = self.db["events"]
        _safe_create_index(events, [("event_id", 1)], name="uk_event_id", unique=True)
        _safe_create_index(events, [("cluster_id", 1)], name="uk_cluster_id", unique=True)
        _safe_create_index(
            events,
            [("safety_status", 1), ("channel_key", 1), ("heat_score", -1)],
            name="idx_channel_heat",
        )

        pipeline_runs = self.db["pipeline_runs"]
        _safe_create_index(pipeline_runs, [("run_id", 1)], name="uk_run_id", unique=True)
        _safe_create_index(
            pipeline_runs,
            [("started_at", 1)],
            name="ttl_started_at",
            expireAfterSeconds=PIPELINE_RUNS_TTL_SECONDS,
        )

        _safe_create_index(self.db["ai_budget_daily"], [("day", 1)], name="uk_day", unique=True)
        self._ensure_heat_timeseries_collection()

        # Users, radars, notifications, delivery logs, quotas
        users = self.db["users"]
        _safe_create_index(users, [("user_id", 1)], name="uk_user_id", unique=True)
        _safe_create_index(users, [("email", 1)], name="uk_email", unique=True)
        _safe_create_index(users, [("rss_token", 1)], name="uk_rss_token", unique=True, sparse=True)

        radar_rules = self.db["radar_rules"]
        _safe_create_index(radar_rules, [("radar_id", 1)], name="uk_radar_id", unique=True)
        _safe_create_index(radar_rules, [("user_id", 1), ("enabled", 1)], name="idx_user_enabled")
        _safe_create_index(
            radar_rules, [("user_id", 1), ("origin_cluster_id", 1)], name="idx_user_origin"
        )
        _safe_create_index(
            radar_rules,
            [("enabled", 1), ("digest_schedule_enabled", 1)],
            name="idx_schedule_enabled",
        )

        notification_channels = self.db["notification_channels"]
        _safe_create_index(
            notification_channels,
            [("channel_config_id", 1)],
            name="uk_channel_config_id",
            unique=True,
        )
        _safe_create_index(
            notification_channels,
            [("user_id", 1), ("channel_type", 1)],
            name="idx_user_type",
        )

        delivery_logs = self.db["delivery_logs"]
        _safe_create_index(
            delivery_logs, [("idempotency_key", 1)], name="uk_idempotency_key", unique=True
        )
        _safe_create_index(
            delivery_logs, [("user_id", 1), ("created_at", -1)], name="idx_user_created"
        )
        _safe_create_index(
            delivery_logs,
            [("user_id", 1), ("channel_type", 1), ("read_at", 1), ("created_at", -1)],
            name="idx_user_inapp_read",
        )
        _safe_create_index(
            delivery_logs,
            [("user_id", 1), ("radar_id", 1), ("channel_type", 1), ("created_at", -1)],
            name="idx_user_radar_inapp",
        )
        _safe_create_index(
            delivery_logs,
            [("created_at", 1)],
            name="ttl_created_at",
            expireAfterSeconds=DELIVERY_LOGS_TTL_SECONDS,
        )

        quota_usage = self.db["quota_usage"]
        _safe_create_index(
            quota_usage,
            [("user_id", 1), ("day", 1), ("metric", 1)],
            name="uk_user_day_metric",
            unique=True,
        )
        _safe_create_index(
            quota_usage,
            [("updated_at", 1)],
            name="ttl_updated_at",
            expireAfterSeconds=QUOTA_USAGE_TTL_SECONDS,
        )

        # Digests, QA logs, admin audit logs
        radar_digests = self.db["radar_digests"]
        _safe_create_index(radar_digests, [("digest_id", 1)], name="uk_digest_id", unique=True)
        _safe_create_index(
            radar_digests, [("radar_id", 1), ("created_at", -1)], name="idx_radar_created"
        )
        _safe_create_index(
            radar_digests,
            [("created_at", 1)],
            name="ttl_created_at",
            expireAfterSeconds=RADAR_DIGESTS_TTL_SECONDS,
        )

        qa_logs = self.db["qa_logs"]
        _safe_create_index(qa_logs, [("qa_id", 1)], name="uk_qa_id", unique=True)
        _safe_create_index(qa_logs, [("user_id", 1), ("created_at", -1)], name="idx_user_created")
        _safe_create_index(
            qa_logs,
            [("created_at", 1)],
            name="ttl_created_at",
            expireAfterSeconds=QA_LOGS_TTL_SECONDS,
        )

        admin_audit_logs = self.db["admin_audit_logs"]
        _safe_create_index(admin_audit_logs, [("audit_id", 1)], name="uk_audit_id", unique=True)
        _safe_create_index(admin_audit_logs, [("created_at", -1)], name="idx_created_at")
        _safe_create_index(
            admin_audit_logs, [("action", 1), ("created_at", -1)], name="idx_action_created"
        )
        _safe_create_index(
            admin_audit_logs,
            [("actor_user_id", 1), ("created_at", -1)],
            name="idx_actor_created",
        )
        _safe_create_index(
            admin_audit_logs,
            [("created_at", 1)],
            name="ttl_created_at",
            expireAfterSeconds=ADMIN_AUDIT_LOGS_TTL_SECONDS,
        )

        sensitive_word_rules = self.db["sensitive_word_rules"]
        _safe_create_index(sensitive_word_rules, [("rule_id", 1)], name="uk_rule_id", unique=True)
        _safe_create_index(
            sensitive_word_rules,
            [("term", 1), ("rule_type", 1)],
            name="uk_term_type",
            unique=True,
        )
        _safe_create_index(
            sensitive_word_rules,
            [("enabled", 1), ("rule_type", 1)],
            name="idx_enabled_type",
        )

        saved_events = self.db["saved_events"]
        _safe_create_index(saved_events, [("saved_id", 1)], name="uk_saved_id", unique=True)
        _safe_create_index(
            saved_events,
            [("user_id", 1), ("event_id", 1)],
            name="uk_user_event",
            unique=True,
        )
        _safe_create_index(
            saved_events,
            [("user_id", 1), ("folder", 1), ("updated_at", -1)],
            name="idx_user_folder_updated",
        )

        intel_reports = self.db["intel_reports"]
        _safe_create_index(intel_reports, [("report_id", 1)], name="uk_report_id", unique=True)
        _safe_create_index(
            intel_reports,
            [("user_id", 1), ("updated_at", -1)],
            name="idx_user_updated",
        )

        report_templates = self.db["report_templates"]
        _safe_create_index(
            report_templates, [("template_id", 1)], name="uk_template_id", unique=True
        )
        _safe_create_index(
            report_templates,
            [("user_id", 1), ("updated_at", -1)],
            name="idx_user_updated",
        )

    def _ensure_heat_timeseries_collection(self) -> None:
        try:
            if hasattr(self.db, "list_collection_names"):
                existing = set(self.db.list_collection_names())
                if "heat_timeseries" in existing:
                    return
            if hasattr(self.db, "create_collection"):
                self.db.create_collection(
                    "heat_timeseries",
                    timeseries={
                        "timeField": "ts",
                        "metaField": "meta",
                        "granularity": "hours",
                    },
                    expireAfterSeconds=HEAT_TIMESERIES_TTL_SECONDS,
                )
        except Exception as exc:
            msg = str(exc)
            code = getattr(exc, "code", None)
            if code == 48 or "already exists" in msg or "NamespaceExists" in msg:
                logger.debug("heat_timeseries collection already exists: %s", exc)
                return
            raise

    def get_radar(self, radar_id: str) -> dict[str, Any] | None:
        return self.db["radar_rules"].find_one({"radar_id": radar_id})

    def set_radar_point_id(
        self,
        radar_id: str,
        point_id: int | None,
        *,
        sync_status: str | None = None,
    ) -> None:
        now = utc_now()
        fields: dict[str, Any] = {"qdrant_point_id": point_id, "updated_at": now}
        if sync_status is not None:
            fields["last_sync_status"] = sync_status
            fields["last_synced_at"] = now
        self.db["radar_rules"].update_one({"radar_id": radar_id}, {"$set": fields})

    def list_enabled_radars(self, channel_key: str | None = None) -> list[dict[str, Any]]:
        radars = list(self.db["radar_rules"].find({"enabled": True}))
        if not channel_key:
            return radars
        return [
            r
            for r in radars
            if not (r.get("channel_keys") or []) or channel_key in (r.get("channel_keys") or [])
        ]

    def get_cluster_centroid(self, cluster_id: str) -> list[float] | None:
        cluster = self.db["event_clusters"].find_one({"cluster_id": cluster_id})
        if not cluster:
            return None
        centroid = cluster.get("centroid_vector")
        return list(centroid) if isinstance(centroid, list) and centroid else None

    def get_event_for_matching(self, cluster_id: str) -> dict[str, Any] | None:
        """Fetch event + cluster centroid, enforcing Fail-Closed safety_status == 'passed'."""
        event = self.db["events"].find_one({"cluster_id": cluster_id})
        if event is None:
            event = self.db["events"].find_one({"event_id": cluster_id})
        if event is None or event.get("safety_status") != "passed":
            return None

        cluster = self.db["event_clusters"].find_one({"cluster_id": cluster_id})
        if cluster is not None and cluster.get("safety_status") != "passed":
            return None

        merged = dict(event)
        if cluster is not None:
            if not merged.get("summary_status") and cluster.get("summary_status"):
                merged["summary_status"] = cluster.get("summary_status")
            if isinstance(cluster.get("centroid_vector"), list) and cluster.get("centroid_vector"):
                merged["centroid_vector"] = list(cluster["centroid_vector"])
            if not merged.get("source_ids") and isinstance(cluster.get("source_ids"), list) and cluster.get("source_ids"):
                merged["source_ids"] = list(cluster["source_ids"])
            if not merged.get("source_names") and isinstance(cluster.get("source_names"), list) and cluster.get("source_names"):
                merged["source_names"] = list(cluster["source_names"])
        return merged

    def list_recent_ready_safe_events(
        self,
        hours: int = 72,
        limit: int = 40,
    ) -> list[dict[str, Any]]:
        """List recent (<= hours) events with safety_status == 'passed' and summary_status == 'ready'."""
        cutoff = utc_now() - timedelta(hours=hours)
        candidates = list(self.db["events"].find({"safety_status": "passed"}))
        cluster_by_id = {
            c.get("cluster_id"): c
            for c in self.db["event_clusters"].find({"safety_status": "passed"})
            if c.get("cluster_id")
        }

        eligible: list[tuple[datetime, float, dict[str, Any]]] = []
        for ev in candidates:
            cid = str(ev.get("cluster_id") or ev.get("event_id") or "")
            cluster = cluster_by_id.get(cid)
            if cluster is None:
                raw_cluster = self.db["event_clusters"].find_one({"cluster_id": cid})
                if raw_cluster is not None:
                    continue
                if ev.get("summary_status") != "ready":
                    continue
            else:
                if cluster.get("safety_status") != "passed":
                    continue
                ev_status = ev.get("summary_status") or cluster.get("summary_status")
                if ev_status != "ready":
                    continue

            ref_ts = ensure_utc(ev.get("updated_at")) or ensure_utc(ev.get("published_at"))
            if ref_ts is None and cluster is not None:
                ref_ts = ensure_utc(cluster.get("last_active_at")) or ensure_utc(
                    cluster.get("updated_at")
                )
            if ref_ts is None or ref_ts < cutoff:
                continue

            enriched = dict(ev)
            if cluster is not None:
                if isinstance(cluster.get("centroid_vector"), list):
                    enriched["centroid_vector"] = list(cluster["centroid_vector"])
                if not enriched.get("source_ids") and isinstance(cluster.get("source_ids"), list) and cluster.get("source_ids"):
                    enriched["source_ids"] = list(cluster["source_ids"])
                if not enriched.get("source_names") and isinstance(cluster.get("source_names"), list) and cluster.get("source_names"):
                    enriched["source_names"] = list(cluster["source_names"])
            eligible.append((ref_ts, float(ev.get("heat_score") or 0.0), enriched))

        eligible.sort(key=lambda item: (item[0], item[1]), reverse=True)
        return [item[2] for item in eligible[:limit]]

    def insert_radar_digest(self, doc: dict[str, Any]) -> None:
        """Persist a Radar AI stage digest audit record."""
        self.db["radar_digests"].insert_one(dict(doc))

    def update_radar_latest_digest(self, radar_id: str, latest_digest: dict[str, Any]) -> None:
        """Atomically mirror the latest stage digest snapshot onto radar_rules."""
        self.db["radar_rules"].update_one(
            {"radar_id": radar_id},
            {"$set": {"latest_digest": dict(latest_digest), "updated_at": utc_now()}},
        )

    def insert_qa_log(self, doc: dict[str, Any]) -> None:
        """Persist an in-corpus cited Q&A audit record."""
        self.db["qa_logs"].insert_one(dict(doc))

    def list_passed_articles_for_clusters(
        self,
        cluster_ids: list[str],
        *,
        limit: int = 24,
    ) -> list[dict[str, Any]]:
        """Load raw_articles with safety_status=='passed' whose parent cluster is also passed."""
        clean_ids = [str(cid).strip() for cid in cluster_ids if str(cid).strip()]
        if not clean_ids:
            return []
        passed_clusters = {
            str(c.get("cluster_id"))
            for c in self.db["event_clusters"].find(
                {"cluster_id": {"$in": clean_ids}, "safety_status": "passed"}
            )
            if c.get("cluster_id")
        }
        if not passed_clusters:
            return []
        articles = list(
            self.db["raw_articles"].find(
                {"cluster_id": {"$in": sorted(passed_clusters)}, "safety_status": "passed"}
            )
        )
        articles.sort(
            key=lambda a: (
                ensure_utc(a.get("published_at"))
                or ensure_utc(a.get("fetched_at"))
                or datetime.min.replace(tzinfo=timezone.utc),
                int(a.get("content_len") or 0),
            ),
            reverse=True,
        )
        return articles[:limit]

    def list_passed_articles_by_ids(
        self,
        article_ids: list[str],
        *,
        channel_key: str | None = None,
    ) -> list[dict[str, Any]]:
        """Load raw_articles by IDs enforcing both article and parent cluster safety_status=='passed'."""
        clean_ids = [str(aid).strip() for aid in article_ids if str(aid).strip()]
        if not clean_ids:
            return []
        query: dict[str, Any] = {
            "article_id": {"$in": clean_ids},
            "safety_status": "passed",
        }
        if channel_key:
            query["channel_key"] = channel_key
        raw_docs = list(self.db["raw_articles"].find(query))
        if not raw_docs:
            return []
        cluster_ids = sorted(
            {str(doc.get("cluster_id")) for doc in raw_docs if doc.get("cluster_id")}
        )
        passed_clusters = (
            {
                str(c.get("cluster_id"))
                for c in self.db["event_clusters"].find(
                    {"cluster_id": {"$in": cluster_ids}, "safety_status": "passed"}
                )
                if c.get("cluster_id")
            }
            if cluster_ids
            else set()
        )
        by_id: dict[str, dict[str, Any]] = {}
        for doc in raw_docs:
            cid = doc.get("cluster_id")
            if not cid or str(cid) not in passed_clusters:
                continue
            by_id[str(doc["article_id"])] = doc
        return [by_id[aid] for aid in clean_ids if aid in by_id]
