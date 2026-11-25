package com.pulsehub.api.api.dto;

import jakarta.validation.constraints.Size;

public record NotificationChannelPatchRequest(
        @Size(max = 50) String label,
        @Size(min = 3, max = 512) String target,
        Boolean enabled
) {
}
