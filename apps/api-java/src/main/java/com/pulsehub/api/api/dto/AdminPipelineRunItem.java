package com.pulsehub.api.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.time.Instant;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdminPipelineRunItem(
        @JsonProperty("run_id") String runId,
        @JsonProperty("trigger") String trigger,
        @JsonProperty("trace_id") String traceId,
        @JsonProperty("started_at") Instant startedAt,
        @JsonProperty("finished_at") Instant finishedAt,
        @JsonProperty("status") String status,
        @JsonProperty("articles_fetched") int articlesFetched,
        @JsonProperty("articles_new") int articlesNew,
        @JsonProperty("clusters_updated") int clustersUpdated,
        @JsonProperty("stage1_passed") int stage1Passed,
        @JsonProperty("stage1_blocked") int stage1Blocked,
        @JsonProperty("stage2_ready") int stage2Ready,
        @JsonProperty("error_summary") String errorSummary,
        @JsonProperty("sources_stats") List<AdminSourceRunStat> sourcesStats
) {
}
