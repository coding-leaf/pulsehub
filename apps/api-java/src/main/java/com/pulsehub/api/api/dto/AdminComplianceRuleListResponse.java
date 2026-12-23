package com.pulsehub.api.api.dto;

import java.util.List;

public record AdminComplianceRuleListResponse(
        List<AdminComplianceRuleItem> items,
        long total
) {
}
