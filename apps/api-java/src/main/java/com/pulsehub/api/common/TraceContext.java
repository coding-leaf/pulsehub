package com.pulsehub.api.common;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Lightweight ThreadLocal trace context shared across HTTP requests,
 * {@link ApiResponse} envelopes, and Redis Streams producers/consumers.
 */
public final class TraceContext {

    public static final String HEADER_NAME = "X-Trace-Id";
    private static final Pattern SAFE_TRACE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private TraceContext() {
    }

    public static String newTraceId() {
        return "tr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    public static String sanitizeOrGenerate(String rawTraceId) {
        if (rawTraceId != null) {
            String trimmed = rawTraceId.trim();
            if (SAFE_TRACE_ID.matcher(trimmed).matches()) {
                return trimmed;
            }
        }
        return newTraceId();
    }

    public static String get() {
        return CURRENT.get();
    }

    public static void set(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            CURRENT.remove();
        } else {
            CURRENT.set(traceId.trim());
        }
    }

    public static String resolve(String explicitTraceId) {
        if (explicitTraceId != null && !explicitTraceId.isBlank()) {
            return explicitTraceId.trim();
        }
        String ambient = CURRENT.get();
        if (ambient != null && !ambient.isBlank()) {
            return ambient;
        }
        return newTraceId();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
