package com.pulsehub.api.messaging;

/**
 * Redis Streams topic and keyspace constants shared with apps/worker-py (v0.2).
 */
public final class StreamTopics {

    public static final String SUMMARY_REQUESTS = "pulse:summary_requests";
    public static final String SUMMARY_COMPLETED = "pulse:summary_completed";
    public static final String DLQ = "pulse:dlq";
    public static final String RADAR_SYNC = "pulse:radar_sync";
    public static final String RADAR_MATCHES = "pulse:radar_matches";
    public static final String OPS_COMMANDS = "pulse:ops_commands";

    public static final String CG_API_EVENTS = "cg-api-events";
    public static final String CACHE_EVENTS_VER_PREFIX = "pulse:cache:events:ver:";

    private StreamTopics() {
    }
}
