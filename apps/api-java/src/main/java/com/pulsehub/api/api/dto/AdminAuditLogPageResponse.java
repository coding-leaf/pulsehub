package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record AdminAuditLogPageResponse(
        @JsonProperty("page") int page,
        @JsonProperty("page_size") int pageSize,
        @JsonProperty("total") long total,
        @JsonProperty("items") List<AdminAuditLogItem> items
) {
}
