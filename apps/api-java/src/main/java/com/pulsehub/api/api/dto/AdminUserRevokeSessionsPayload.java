package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record AdminUserRevokeSessionsPayload(
        @JsonProperty("user_id") String userId,
        @JsonProperty("token_version") long tokenVersion,
        @JsonProperty("revoked") boolean revoked
) {
}
