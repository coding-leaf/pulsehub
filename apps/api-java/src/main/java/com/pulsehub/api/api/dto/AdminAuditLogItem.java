package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.Map;

public record AdminAuditLogItem(
        @JsonProperty("audit_id") String auditId,
        @JsonProperty("actor_user_id") String actorUserId,
        @JsonProperty("actor_email") String actorEmail,
        @JsonProperty("actor_ip") String actorIp,
        @JsonProperty("action") String action,
        @JsonProperty("target_type") String targetType,
        @JsonProperty("target_id") String targetId,
        @JsonProperty("reason") String reason,
        @JsonProperty("before") Map<String, Object> before,
        @JsonProperty("after") Map<String, Object> after,
        @JsonProperty("created_at") Instant createdAt
) {
}
