package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminAuditLogItem;
import com.pulsehub.api.api.dto.AdminAuditLogPageResponse;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Immutable 180-day administrative audit log recorder and paginated query service.
 * Strictly strips sensitive or compliance-prohibited keys (blocked titles, URLs, passwords, tokens, secrets).
 */
@Service
public class AdminAuditLogService {

    public static final String COLLECTION = "admin_audit_logs";
    public static final String SCHEMA_VERSION = "0.9";
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_REASON_LENGTH = 240;

    private static final Set<String> FORBIDDEN_METADATA_KEYS = Set.of(
            "title",
            "representative_title",
            "event_title",
            "url",
            "canonical_url",
            "password",
            "password_hash",
            "new_password",
            "current_password",
            "rss_token",
            "target_encrypted",
            "webhook_url",
            "webhook_url_encrypted",
            "secret",
            "jwt_secret",
            "encryption_secret",
            "api_key"
    );

    private final MongoTemplate mongoTemplate;

    public AdminAuditLogService(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    public AdminAuditLogItem record(AuditEntryInput input) {
        if (input == null) {
            return null;
        }
        Instant now = Instant.now();
        String auditId = "aud_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String actorUserId = input.actor() != null ? normalizeOrDefault(input.actor().userId(), "unknown") : "unknown";
        String actorEmail = input.actor() != null ? normalizeOrDefault(input.actor().email(), "unknown") : "unknown";
        String actorIp = normalizeOrDefault(input.actorIp(), "unknown");
        String action = normalizeOrDefault(input.action(), "unknown");
        String targetType = normalizeOrDefault(input.targetType(), "unknown");
        String targetId = normalizeOrDefault(input.targetId(), "unknown");
        String reason = sanitizeReason(input.reason());
        Map<String, Object> before = sanitizeMetadata(input.before());
        Map<String, Object> after = sanitizeMetadata(input.after());

        Document doc = new Document();
        doc.put("audit_id", auditId);
        doc.put("actor_user_id", actorUserId);
        doc.put("actor_email", actorEmail);
        doc.put("actor_ip", actorIp);
        doc.put("action", action);
        doc.put("target_type", targetType);
        doc.put("target_id", targetId);
        doc.put("reason", reason);
        doc.put("before", before != null ? new Document(before) : null);
        doc.put("after", after != null ? new Document(after) : null);
        doc.put("created_at", Date.from(now));
        doc.put("schema_version", SCHEMA_VERSION);

        if (mongoTemplate != null) {
            mongoTemplate.insert(doc, COLLECTION);
        }

        return new AdminAuditLogItem(
                auditId,
                actorUserId,
                actorEmail,
                actorIp,
                action,
                targetType,
                targetId,
                reason,
                before,
                after,
                now
        );
    }

    public AdminAuditLogPageResponse listAuditLogs(AdminAuditLogQuery query) {
        int page = query != null ? Math.max(1, query.page()) : 1;
        int pageSize = query != null ? Math.max(1, Math.min(MAX_PAGE_SIZE, query.pageSize())) : 20;

        List<Criteria> filters = new ArrayList<>();
        if (query != null) {
            addExactFilter(filters, "action", query.action());
            addExactFilter(filters, "actor_user_id", query.actorUserId());
            addExactFilter(filters, "target_type", query.targetType());
        }

        Query countQuery = new Query();
        Query pageQuery = new Query();
        if (!filters.isEmpty()) {
            Criteria combined = filters.size() == 1
                    ? filters.get(0)
                    : new Criteria().andOperator(filters.toArray(new Criteria[0]));
            countQuery.addCriteria(combined);
            pageQuery.addCriteria(combined);
        }

        if (mongoTemplate == null) {
            return new AdminAuditLogPageResponse(page, pageSize, 0L, List.of());
        }

        long total = mongoTemplate.count(countQuery, COLLECTION);
        pageQuery.with(Sort.by(Sort.Direction.DESC, "created_at"))
                .skip((long) (page - 1) * pageSize)
                .limit(pageSize);

        List<Document> docs = mongoTemplate.find(pageQuery, Document.class, COLLECTION);
        List<AdminAuditLogItem> items = (docs == null || docs.isEmpty())
                ? List.of()
                : docs.stream().map(AdminAuditLogService::toItem).toList();
        return new AdminAuditLogPageResponse(page, pageSize, total, items);
    }

    private static void addExactFilter(List<Criteria> filters, String field, String rawValue) {
        if (rawValue != null && !rawValue.isBlank()) {
            filters.add(Criteria.where(field).is(rawValue.trim()));
        }
    }

    private static AdminAuditLogItem toItem(Document doc) {
        return new AdminAuditLogItem(
                asString(doc.get("audit_id")),
                asString(doc.get("actor_user_id")),
                asString(doc.get("actor_email")),
                asString(doc.get("actor_ip")),
                asString(doc.get("action")),
                asString(doc.get("target_type")),
                asString(doc.get("target_id")),
                asString(doc.get("reason")),
                asSanitizedMap(doc.get("before")),
                asSanitizedMap(doc.get("after")),
                asInstant(doc.get("created_at"))
        );
    }

    private static Map<String, Object> sanitizeMetadata(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                continue;
            }
            String normalizedKey = entry.getKey().trim().toLowerCase(Locale.ROOT);
            if (FORBIDDEN_METADATA_KEYS.contains(normalizedKey)) {
                continue;
            }
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> nested) {
                Map<String, Object> nestedInput = new LinkedHashMap<>();
                nested.forEach((k, v) -> {
                    if (k != null) {
                        nestedInput.put(String.valueOf(k), v);
                    }
                });
                Map<String, Object> nestedSanitized = sanitizeMetadata(nestedInput);
                if (nestedSanitized != null) {
                    sanitized.put(entry.getKey(), nestedSanitized);
                }
            } else {
                sanitized.put(entry.getKey(), value);
            }
        }
        return sanitized.isEmpty() ? null : sanitized;
    }

    private static Map<String, Object> asSanitizedMap(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Document document) {
            return sanitizeMetadata(document);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((k, v) -> {
                if (k != null) {
                    copy.put(String.valueOf(k), v);
                }
            });
            return sanitizeMetadata(copy);
        }
        return null;
    }

    private static String sanitizeReason(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.length() <= MAX_REASON_LENGTH ? trimmed : trimmed.substring(0, MAX_REASON_LENGTH);
    }

    private static String normalizeOrDefault(String raw, String fallback) {
        return (raw == null || raw.isBlank()) ? fallback : raw.trim();
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Instant asInstant(Object value) {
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

    public record AuditEntryInput(
            AuthenticatedUser actor,
            String actorIp,
            String action,
            String targetType,
            String targetId,
            String reason,
            Map<String, Object> before,
            Map<String, Object> after
    ) {
    }

    public record AdminAuditLogQuery(
            String action,
            String actorUserId,
            String targetType,
            int page,
            int pageSize
    ) {
    }
}
