package com.pulsehub.api.common;

import java.time.Instant;
import java.util.Date;

/**
 * Shared null-safe BSON {@link org.bson.Document} value conversion helpers.
 */
public final class BsonDocumentUtils {

    private BsonDocumentUtils() {
    }

    public static String asString(Object value) {
        return value != null ? value.toString() : null;
    }

    public static String asString(Object value, String fallback) {
        return value != null ? value.toString() : fallback;
    }

    public static int toInt(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    public static long toLong(Object value, long fallback) {
        return value instanceof Number number ? number.longValue() : fallback;
    }

    public static double toDouble(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    public static Instant toInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof Date date) {
            return date.toInstant();
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                return Instant.parse(str.trim());
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }
}
