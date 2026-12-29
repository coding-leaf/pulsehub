package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/**
 * REST DTOs for event cohesion checks, smart library grouping, and save-time suggestions
 * (1:1 {@code snake_case} contract aligned with {@code contracts/openapi-skeleton.yaml}).
 */
public final class CohesionDtos {

    private CohesionDtos() {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CohesionCheckRequest(
            @NotEmpty @Size(max = 12) @JsonProperty("event_ids") List<String> eventIds
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CohesionGroupSummary(
            @JsonProperty("group_id") String groupId,
            @JsonProperty("suggested_label") String suggestedLabel,
            @JsonProperty("shared_keywords") List<String> sharedKeywords,
            @JsonProperty("event_ids") List<String> eventIds,
            @JsonProperty("avg_similarity") double avgSimilarity
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CohesionCheckResponse(
            @JsonProperty("cohesion_level") String cohesionLevel,
            @JsonProperty("cohesion_score") double cohesionScore,
            @JsonProperty("groups") List<CohesionGroupSummary> groups,
            @JsonProperty("outlier_event_ids") List<String> outlierEventIds,
            @JsonProperty("skipped_count") int skippedCount,
            @JsonProperty("warning") String warning
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LibraryGroupItem(
            @JsonProperty("saved_id") String savedId,
            @JsonProperty("event_id") String eventId,
            @JsonProperty("cluster_id") String clusterId,
            @JsonProperty("title") String title,
            @JsonProperty("summary_lead") String summaryLead,
            @JsonProperty("channel_key") String channelKey,
            @JsonProperty("folder") String folder,
            @JsonProperty("tags") List<String> tags,
            @JsonProperty("suggested_tags") List<String> suggestedTags,
            @JsonProperty("source_count") int sourceCount,
            @JsonProperty("heat_score") double heatScore,
            @JsonProperty("updated_at") Instant updatedAt
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LibraryTopicGroup(
            @JsonProperty("group_id") String groupId,
            @JsonProperty("suggested_label") String suggestedLabel,
            @JsonProperty("shared_keywords") List<String> sharedKeywords,
            @JsonProperty("avg_similarity") double avgSimilarity,
            @JsonProperty("items") List<LibraryGroupItem> items
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LibraryGroupSummary(
            @JsonProperty("total_events") int totalEvents,
            @JsonProperty("grouped_events") int groupedEvents,
            @JsonProperty("group_count") int groupCount,
            @JsonProperty("outlier_count") int outlierCount
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LibraryGroupsResponse(
            @JsonProperty("groups") List<LibraryTopicGroup> groups,
            @JsonProperty("outliers") List<LibraryGroupItem> outliers,
            @JsonProperty("summary") LibraryGroupSummary summary
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LibrarySuggestionsResponse(
            @JsonProperty("event_id") String eventId,
            @JsonProperty("suggested_folder") String suggestedFolder,
            @JsonProperty("suggested_folder_reason") String suggestedFolderReason,
            @JsonProperty("suggested_tags") List<String> suggestedTags
    ) {
    }
}
