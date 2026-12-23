"""Centralized Redis 7 keyspace prefixes, stream topics, consumer groups, and TTL constants."""

from __future__ import annotations

# Stream topics
STREAM_SUMMARY_REQUESTS = "pulse:summary_requests"
STREAM_SUMMARY_COMPLETED = "pulse:summary_completed"
STREAM_RADAR_SYNC = "pulse:radar_sync"
STREAM_RADAR_MATCHES = "pulse:radar_matches"
STREAM_OPS_COMMANDS = "pulse:ops_commands"
STREAM_AI_REQUESTS = "pulse:ai_requests"
STREAM_REPORT_REQUESTS = "pulse:report_requests"
STREAM_DLQ = "pulse:dlq"

# Consumer groups
CONSUMER_GROUP_SYNTHESIS = "cg-worker-synthesis"
CONSUMER_GROUP_RADARS = "cg-worker-radars"
CONSUMER_GROUP_OPS = "cg-worker-ops"
CONSUMER_GROUP_AI = "cg-worker-ai"
CONSUMER_GROUP_REPORTS = "cg-worker-reports"
GROUP_AI_REQUESTS = CONSUMER_GROUP_AI  # backward-compatible alias

# Non-stream Redis key prefixes & TTLs
AI_RPC_REPLY_KEY_PREFIX = "pulse:rpc:reply:"
AI_RPC_REPLY_TTL_SECONDS = 60

RETRY_HASH_PREFIX = "pulse:retry:"
RETRY_HASH_TTL_SECONDS = 86_400

DEDUP_FP_KEY_PREFIX = "pulse:dedup:fp:"
SUMMARY_LOCK_KEY_PREFIX = "pulse:lock:summary:"

TREND_CACHE_KEY_PREFIX = "pulse:cache:hot:"
TREND_CACHE_TTL_SECONDS = 300

WORKER_HEARTBEAT_KEY_PREFIX = "pulse:heartbeat:worker:"
WORKER_HEARTBEAT_TTL_SECONDS = 90
