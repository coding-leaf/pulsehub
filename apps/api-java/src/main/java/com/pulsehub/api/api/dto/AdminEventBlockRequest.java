package com.pulsehub.api.api.dto;

import jakarta.validation.constraints.Size;

public record AdminEventBlockRequest(
        String reason,
        @Size(max = 200) String note
) {
}
