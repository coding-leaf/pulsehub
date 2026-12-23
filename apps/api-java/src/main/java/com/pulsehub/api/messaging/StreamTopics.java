package com.pulsehub.api.messaging;

/**
 * Redis Streams topic and keyspace constants shared with apps/worker-py (v0.3).
 */
public final class StreamTopics {

    public static final String SUMMARY_REQUESTS = "pulse:summary_requests";
    public static final String SUMMARY_COMPLETED = "pulse:summary_completed";
    public static final String DLQ = "pulse:dlq";
    public static final String RADAR_SYNC = "pulse:radar_sync";
    public static final String RADAR_MATCHES = "pulse:radar_matches";
    public static final String OPS_COMMANDS = "pulse:ops_commands";
    public static final String AI_REQUESTS = "pulse:ai_requests";
    public static final String REPORT_REQUESTS = "pulse:report_requests";

    public static final String CG_API_EVENTS = "cg-api-events";
    public static final String CG_API_NOTIFICATIONS = "cg-api-notifications";
    public static final String CG_WORKER_SYNTHESIS = "cg-worker-synthesis";
    public static final String CG_WORKER_RADARS = "cg-worker-radars";
    public static final String CG_WORKER_OPS = "cg-worker-ops";
    public static final String CG_WORKER_AI = "cg-worker-ai";
    public static final String CG_WORKER_REPORTS = "cg-worker-reports";
    public static final String CG_ADMIN_OPS = "cg-admin-ops";
    public static final String CACHE_EVENTS_VER_PREFIX = "pulse:cache:events:ver:";
    public static final String RPC_REPLY_PREFIX = "pulse:rpc:reply:";
    public static final String WORKER_HEARTBEAT_PREFIX = "pulse:heartbeat:worker:";
    public static final String OPS_ALERT_COOLDOWN_PREFIX = "pulse:ops:alert_cd:";
    public static final long MAX_STREAM_LEN = 10_000L;

    private StreamTopics() {
    }
}
