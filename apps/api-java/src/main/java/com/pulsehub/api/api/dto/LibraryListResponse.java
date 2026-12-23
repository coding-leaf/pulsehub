package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record LibraryListResponse(
        List<SavedEventItemResponse> items,
        long total,
        List<FolderCount> folders,
        @JsonProperty("all_tags") List<String> allTags
) {

    public record FolderCount(
            String name,
            long count
    ) {
    }
}
