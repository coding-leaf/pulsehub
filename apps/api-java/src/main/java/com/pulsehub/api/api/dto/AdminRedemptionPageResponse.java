package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminRedemptionPageResponse(
        @JsonProperty("items") List<AdminRedemptionCodeItem> items,
        @JsonProperty("page") int page,
        @JsonProperty("size") int size,
        @JsonProperty("total") long total,
        @JsonProperty("summary") AdminRedemptionSummary summary
) {
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AdminRedemptionSummary(
            @JsonProperty("active") long active,
            @JsonProperty("redeemed") long redeemed,
            @JsonProperty("revoked") long revoked,
            @JsonProperty("expired") long expired
    ) {
    }
}
