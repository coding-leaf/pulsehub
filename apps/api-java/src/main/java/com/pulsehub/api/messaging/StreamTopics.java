package com.pulsehub.api.messaging;

/**
 * Redis Streams topic constants shared with apps/worker-py.
 */
public final class StreamTopics {

    public static final String SUMMARY_REQUESTS = "pulse:summary_requests";
    public static final String SUMMARY_COMPLETED = "pulse:summary_completed";
    public static final String RADAR_MATCHES = "pulse:radar_matches";
    public static final String DLQ = "pulse:dlq";

    private StreamTopics() {
    }
}
