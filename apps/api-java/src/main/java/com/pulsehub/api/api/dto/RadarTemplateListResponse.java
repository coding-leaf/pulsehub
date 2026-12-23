package com.pulsehub.api.api.dto;

import java.util.List;

public record RadarTemplateListResponse(
        List<RadarTemplateDto> items
) {
}
