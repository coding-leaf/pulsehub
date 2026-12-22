package com.pulsehub.api.api.dto;

import jakarta.validation.constraints.Size;

public record AdminUserRevokeSessionsRequest(
        @Size(max = 200) String reason
) {
}
