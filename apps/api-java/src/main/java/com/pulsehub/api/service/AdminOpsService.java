package com.pulsehub.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.AdminAiBudgetPayload;
import com.pulsehub.api.api.dto.AdminDlqBatchDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqBatchReplayPayload;
import com.pulsehub.api.api.dto.AdminDlqDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminDlqReplayPayload;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminPipelineRunItem;
import com.pulsehub.api.api.dto.AdminSafetyStatsPayload;
import com.pulsehub.api.api.dto.AdminSourceRunStat;
import com.pulsehub.api.common.BsonDocumentUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.messaging.OpsCommandPublisher.PublishedOpsCommand;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Administrative operations control plane: pipeline run audits, manual crawl dispatch,
 * privacy-preserving safety statistics, DLQ inspection & whitelisted replay, and AI budget circuit reset.
 */
@Service
public class AdminOpsService {

    private static final int MAX_PIPELINE_RUNS_LIMIT = 50;
    private static final int MAX_SAFETY_DAYS = 30;
    private static final int MAX_HYDRATE_LIMIT = 200;
    private static final String UNSPECIFIED_REASON = "unspecified";

    private final MongoTemplate mongoTemplate;
    private final OpsCommandPublisher opsCommandPublisher;
    private final SlidingWindowRateLimiter rateLimiter;
    private final AdminDlqService dlqService;
    private final AdminAiBillingService aiBillingService;

    public AdminOpsService(
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate,
            OpsCommandPublisher opsCommandPublisher,
            SlidingWindowRateLimiter rateLimiter,
            ObjectMapper objectMapper
    ) {
        this.mongoTemplate = mongoTemplate;
        this.opsCommandPublisher = opsCommandPublisher;
        this.rateLimiter = rateLimiter;
        this.dlqService = new AdminDlqService(redisTemplate, objectMapper);
        this.aiBillingService = new AdminAiBillingService(mongoTemplate);
    }

    public List<AdminPipelineRunItem> listPipelineRuns(int limit) {
        validateRange(limit, 1, MAX_PIPELINE_RUNS_LIMIT, "limit");
        Query query = new Query()
                .with(Sort.by(Sort.Order.desc("started_at")))
                .limit(limit);
        List<Document> docs = mongoTemplate.find(query, Document.class, "pipeline_runs");
        if (docs == null || docs.isEmpty()) {
            return List.of();
        }
        return docs.stream()
                .map(AdminOpsService::toPipelineRunItem)
                .toList();
    }

    public AdminOpsCommandPayload triggerCrawl(String sourceId, String operatorId) {
        String normalizedSourceId = (sourceId == null || sourceId.isBlank()) ? null : sourceId.trim();
        if (normalizedSourceId != null) {
            boolean exists = mongoTemplate.exists(
                    Query.query(Criteria.where("source_id").is(normalizedSourceId)),
                    "sources"
            );
            if (!exists) {
                throw new PulseHubException(ErrorCode.NOT_FOUND, "source not found: " + normalizedSourceId);
            }
        }
        rateLimiter.checkAllowed(RateLimitPolicies.ADMIN_CRAWL, operatorId);
        PublishedOpsCommand published = opsCommandPublisher.publishCrawlTrigger(normalizedSourceId, operatorId, null);
        return new AdminOpsCommandPayload(
                published.commandId(),
                OpsCommandPublisher.EVENT_CRAWL_TRIGGER,
                normalizedSourceId,
                true
        );
    }

    /**
     * Strictly sanitized safety gate stats: projects only status, reason, and timestamp.
     * Never reads or exposes representative_title, url, or any raw content.
     */
    public AdminSafetyStatsPayload getSafetyStats(int days) {
        validateRange(days, 1, MAX_SAFETY_DAYS, "days");
        LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);
        LocalDate startDay = todayUtc.minusDays(days - 1L);
        Instant windowStart = startDay.atStartOfDay(ZoneOffset.UTC).toInstant();

        Query query = Query.query(Criteria.where("updated_at").gte(windowStart));
        query.fields()
                .include("safety_status")
                .include("safety_reason")
                .include("updated_at")
                .exclude("_id");

        List<Document> docs = mongoTemplate.find(query, Document.class, "event_clusters");

        TreeMap<String, DailyCounter> dailyBuckets = new TreeMap<>();
        for (int i = 0; i < days; i++) {
            dailyBuckets.put(startDay.plusDays(i).toString(), new DailyCounter());
        }

        long totalPassed = 0L;
        long totalBlocked = 0L;
        long totalPending = 0L;
        Map<String, Long> reasonCounter = new HashMap<>();

        if (docs != null) {
            for (Document doc : docs) {
                String status = asString(doc.get("safety_status"), "");
                Instant updatedAt = toInstant(doc.get("updated_at"));
                String dayKey = updatedAt != null ? LocalDate.ofInstant(updatedAt, ZoneOffset.UTC).toString() : null;
                DailyCounter bucket = dayKey != null ? dailyBuckets.get(dayKey) : null;

                if (SafetyStatus.PASSED.getValue().equals(status)) {
                    totalPassed++;
                    if (bucket != null) {
                        bucket.passed++;
                    }
                } else if (SafetyStatus.BLOCKED.getValue().equals(status)) {
                    totalBlocked++;
                    if (bucket != null) {
                        bucket.blocked++;
                    }
                    String rawReason = asString(doc.get("safety_reason"), null);
                    String reason = (rawReason == null || rawReason.isBlank()) ? UNSPECIFIED_REASON : rawReason.trim();
                    reasonCounter.merge(reason, 1L, Long::sum);
                } else if (SafetyStatus.PENDING.getValue().equals(status)) {
                    totalPending++;
                }
            }
        }

        List<AdminSafetyStatsPayload.ReasonCount> reasonCounts = reasonCounter.entrySet().stream()
                .map(e -> new AdminSafetyStatsPayload.ReasonCount(e.getKey(), e.getValue()))
                .sorted(Comparator
                        .comparingLong(AdminSafetyStatsPayload.ReasonCount::count).reversed()
                        .thenComparing(AdminSafetyStatsPayload.ReasonCount::reason))
                .toList();

        List<AdminSafetyStatsPayload.DailyBucket> dailySeries = dailyBuckets.entrySet().stream()
                .map(e -> new AdminSafetyStatsPayload.DailyBucket(e.getKey(), e.getValue().passed, e.getValue().blocked))
                .toList();

        return new AdminSafetyStatsPayload(days, totalPassed, totalBlocked, totalPending, reasonCounts, dailySeries);
    }

    public AdminDlqListPayload listDlq(int limit) {
        return dlqService.listDlq(limit);
    }

    public AdminDlqReplayPayload replayDlqEntry(String entryId) {
        return dlqService.replayDlqEntry(entryId);
    }

    public AdminDlqDeletePayload deleteDlqEntry(String entryId) {
        return dlqService.deleteDlqEntry(entryId);
    }

    public AdminDlqBatchReplayPayload batchReplayDlq(List<String> rawEntryIds) {
        return dlqService.batchReplayDlq(rawEntryIds);
    }

    public AdminDlqBatchDeletePayload batchDeleteDlq(List<String> rawEntryIds) {
        return dlqService.batchDeleteDlq(rawEntryIds);
    }

    public AdminOpsCommandPayload triggerTrendsRefresh(int days, String operatorId) {
        validateRange(days, 1, MAX_SAFETY_DAYS, "days");
        String subject = (operatorId == null || operatorId.isBlank()) ? "admin" : operatorId.trim();
        rateLimiter.checkAllowed(RateLimitPolicies.ADMIN_CRAWL, subject);
        PublishedOpsCommand published = opsCommandPublisher.publishTrendsRefresh(days, subject, null);
        return new AdminOpsCommandPayload(
                published.commandId(),
                published.eventType(),
                null,
                true
        );
    }

    public AdminOpsCommandPayload triggerHydrateShortArticles(int limit, String sourceId, String operatorId) {
        validateRange(limit, 1, MAX_HYDRATE_LIMIT, "limit");
        String subject = (operatorId == null || operatorId.isBlank()) ? "admin" : operatorId.trim();
        rateLimiter.checkAllowed(RateLimitPolicies.ADMIN_CRAWL, subject);
        String normalizedSourceId = (sourceId == null || sourceId.isBlank()) ? null : sourceId.trim();
        PublishedOpsCommand published = opsCommandPublisher.publishHydrateShortArticles(
                limit,
                normalizedSourceId,
                subject,
                null
        );
        return new AdminOpsCommandPayload(
                published.commandId(),
                published.eventType(),
                published.sourceId(),
                true
        );
    }

    public AdminAiBudgetPayload resetAiBudgetCircuit() {
        return aiBillingService.resetAiBudgetCircuit();
    }

    private static AdminPipelineRunItem toPipelineRunItem(Document doc) {
        List<AdminSourceRunStat> sourceStats = parseSourceStats(doc.get("sources_stats"));
        return new AdminPipelineRunItem(
                asString(doc.get("run_id"), ""),
                asString(doc.get("trigger"), "scheduled"),
                asString(doc.get("trace_id"), null),
                toInstant(doc.get("started_at")),
                toInstant(doc.get("finished_at")),
                asString(doc.get("status"), "running"),
                toInt(doc.get("articles_fetched"), 0),
                toInt(doc.get("articles_new"), 0),
                toInt(doc.get("clusters_updated"), 0),
                toInt(doc.get("stage1_passed"), 0),
                toInt(doc.get("stage1_blocked"), 0),
                toInt(doc.get("stage2_ready"), 0),
                asString(doc.get("error_summary"), null),
                sourceStats
        );
    }

    private static List<AdminSourceRunStat> parseSourceStats(Object rawStats) {
        if (!(rawStats instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<AdminSourceRunStat> stats = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                stats.add(new AdminSourceRunStat(
                        asString(map.get("source_id"), ""),
                        toInt(map.get("fetched"), 0),
                        toInt(map.get("inserted"), 0),
                        asString(map.get("status"), "unknown"),
                        asString(map.get("error"), null),
                        toLong(map.get("duration_ms"), 0L)
                ));
            }
        }
        return stats;
    }

    private static void validateRange(int value, int min, int max, String fieldName) {
        if (value < min || value > max) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    fieldName + " must be between " + min + " and " + max
            );
        }
    }

    private static String asString(Object value, String fallback) {
        return BsonDocumentUtils.asString(value, fallback);
    }

    private static int toInt(Object value, int fallback) {
        return BsonDocumentUtils.toInt(value, fallback);
    }

    private static long toLong(Object value, long fallback) {
        return BsonDocumentUtils.toLong(value, fallback);
    }

    private static Instant toInstant(Object value) {
        return BsonDocumentUtils.toInstant(value);
    }

    private static final class DailyCounter {
        private long passed;
        private long blocked;
    }
}
