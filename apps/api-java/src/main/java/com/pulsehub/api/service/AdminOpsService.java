package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.AdminAiBudgetPayload;
import com.pulsehub.api.api.dto.AdminDlqBatchDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqBatchReplayPayload;
import com.pulsehub.api.api.dto.AdminDlqDeletePayload;
import com.pulsehub.api.api.dto.AdminDlqItem;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminDlqReplayPayload;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminPipelineRunItem;
import com.pulsehub.api.api.dto.AdminSafetyStatsPayload;
import com.pulsehub.api.api.dto.AdminSourceItem;
import com.pulsehub.api.api.dto.AdminSourceRunStat;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.messaging.OpsCommandPublisher.PublishedOpsCommand;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Range;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Administrative operations control plane: source health & circuit controls,
 * pipeline run audits, manual crawl dispatch, privacy-preserving safety statistics,
 * DLQ inspection & whitelisted replay, and AI budget circuit reset.
 */
@Service
public class AdminOpsService {

    private static final Logger log = LoggerFactory.getLogger(AdminOpsService.class);
    private static final double DEFAULT_BUDGET_LIMIT_USD = 5.0;
    private static final int MAX_PIPELINE_RUNS_LIMIT = 50;
    private static final int MAX_DLQ_LIMIT = 50;
    private static final int MAX_DLQ_BATCH_SIZE = 50;
    private static final int MAX_DLQ_RAW_PAYLOAD_LENGTH = 4096;
    private static final int MAX_SAFETY_DAYS = 30;
    private static final int MAX_HYDRATE_LIMIT = 200;
    private static final String UNSPECIFIED_REASON = "unspecified";

    private static final Set<String> REPLAY_ALLOWED_STREAMS = Set.of(
            StreamTopics.SUMMARY_REQUESTS,
            StreamTopics.RADAR_SYNC,
            StreamTopics.RADAR_MATCHES,
            StreamTopics.OPS_COMMANDS
    );

    private final MongoTemplate mongoTemplate;
    private final StringRedisTemplate redisTemplate;
    private final OpsCommandPublisher opsCommandPublisher;
    private final SlidingWindowRateLimiter rateLimiter;
    private final ObjectMapper objectMapper;

    public AdminOpsService(
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate,
            OpsCommandPublisher opsCommandPublisher,
            SlidingWindowRateLimiter rateLimiter,
            ObjectMapper objectMapper
    ) {
        this.mongoTemplate = mongoTemplate;
        this.redisTemplate = redisTemplate;
        this.opsCommandPublisher = opsCommandPublisher;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
    }

    public List<AdminSourceItem> listSources() {
        Query query = new Query().with(Sort.by(
                Sort.Order.asc("region"),
                Sort.Order.asc("default_channel_key"),
                Sort.Order.asc("source_id")
        ));
        List<Document> docs = mongoTemplate.find(query, Document.class, "sources");
        if (docs == null || docs.isEmpty()) {
            return List.of();
        }
        return docs.stream()
                .map(AdminOpsService::toSourceItem)
                .sorted(Comparator
                        .comparing(AdminSourceItem::region, Comparator.nullsLast(String::compareTo))
                        .thenComparing(AdminSourceItem::defaultChannelKey, Comparator.nullsLast(String::compareTo))
                        .thenComparing(AdminSourceItem::sourceId, Comparator.nullsLast(String::compareTo)))
                .toList();
    }

    public AdminSourceItem updateSourceEnabled(String sourceId, boolean enabled) {
        String normalizedSourceId = requireNonBlank(sourceId, "source_id");
        Document updated = mongoTemplate.findAndModify(
                Query.query(Criteria.where("source_id").is(normalizedSourceId)),
                new Update().set("enabled", enabled),
                FindAndModifyOptions.options().returnNew(true),
                Document.class,
                "sources"
        );
        if (updated == null) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "source not found: " + normalizedSourceId);
        }
        return toSourceItem(updated);
    }

    public AdminOpsCommandPayload resetSourceCircuit(String sourceId, String operatorId) {
        String normalizedSourceId = requireNonBlank(sourceId, "source_id");
        Document updated = mongoTemplate.findAndModify(
                Query.query(Criteria.where("source_id").is(normalizedSourceId)),
                new Update()
                        .set("circuit_state", "closed")
                        .set("failure_count", 0)
                        .set("circuit_open_until", null)
                        .set("last_error", null),
                FindAndModifyOptions.options().returnNew(true),
                Document.class,
                "sources"
        );
        if (updated == null) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "source not found: " + normalizedSourceId);
        }
        PublishedOpsCommand published = opsCommandPublisher.publishResetCircuit(normalizedSourceId, operatorId, null);
        return new AdminOpsCommandPayload(
                published.commandId(),
                OpsCommandPublisher.EVENT_SOURCE_RESET_CIRCUIT,
                normalizedSourceId,
                true
        );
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
        validateRange(limit, 1, MAX_DLQ_LIMIT, "limit");
        long totalCount = safeStreamSize(StreamTopics.DLQ);
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream()
                .reverseRange(StreamTopics.DLQ, Range.unbounded(), Limit.limit().count(limit));
        if (records == null || records.isEmpty()) {
            return new AdminDlqListPayload(totalCount, List.of());
        }
        List<AdminDlqItem> items = records.stream()
                .map(this::toDlqItem)
                .toList();
        return new AdminDlqListPayload(totalCount, items);
    }

    public AdminDlqReplayPayload replayDlqEntry(String entryId) {
        String normalizedEntryId = requireNonBlank(entryId, "entry_id");
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream()
                .range(StreamTopics.DLQ, Range.closed(normalizedEntryId, normalizedEntryId));
        if (records == null || records.isEmpty()) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "dlq entry not found: " + normalizedEntryId);
        }

        MapRecord<String, Object, Object> record = records.get(0);
        Map<Object, Object> raw = record.getValue();
        JsonNode payloadNode = parseJsonNode(asString(raw != null ? raw.get("payload") : null, null));

        String originStream = extractString(payloadNode, "origin_stream", raw, "origin_stream");
        if (originStream == null || !REPLAY_ALLOWED_STREAMS.contains(originStream)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "origin_stream is not allowed for replay: " + originStream
            );
        }

        Map<String, String> replayedFields = extractRawEnvelopeFields(payloadNode, raw);
        if (replayedFields.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "dlq entry missing raw_envelope");
        }

        MapRecord<String, String, String> replayRecord = StreamRecords
                .newRecord()
                .in(originStream)
                .ofMap(replayedFields);

        RecordId replayedId = redisTemplate.opsForStream().add(
                replayRecord,
                RedisStreamCommands.XAddOptions.maxlen(StreamTopics.MAX_STREAM_LEN).approximateTrimming(true)
        );
        redisTemplate.opsForStream().delete(StreamTopics.DLQ, normalizedEntryId);

        return new AdminDlqReplayPayload(
                normalizedEntryId,
                originStream,
                replayedId != null ? replayedId.getValue() : null,
                true
        );
    }

    public AdminDlqDeletePayload deleteDlqEntry(String entryId) {
        String normalizedEntryId = requireNonBlank(entryId, "entry_id");
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream()
                .range(StreamTopics.DLQ, Range.closed(normalizedEntryId, normalizedEntryId));
        if (records == null || records.isEmpty()) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "dlq entry not found: " + normalizedEntryId);
        }
        redisTemplate.opsForStream().delete(StreamTopics.DLQ, normalizedEntryId);
        return new AdminDlqDeletePayload(normalizedEntryId, true);
    }

    public AdminDlqBatchReplayPayload batchReplayDlq(List<String> rawEntryIds) {
        List<String> entryIds = normalizeBatchEntryIds(rawEntryIds);
        int succeeded = 0;
        List<AdminDlqBatchReplayPayload.EntryError> errors = new ArrayList<>();
        for (String id : entryIds) {
            try {
                replayDlqEntry(id);
                succeeded++;
            } catch (Exception ex) {
                errors.add(new AdminDlqBatchReplayPayload.EntryError(
                        id,
                        ex.getMessage() != null ? ex.getMessage() : "replay failed"
                ));
            }
        }
        return new AdminDlqBatchReplayPayload(entryIds.size(), succeeded, errors.size(), errors);
    }

    public AdminDlqBatchDeletePayload batchDeleteDlq(List<String> rawEntryIds) {
        List<String> entryIds = normalizeBatchEntryIds(rawEntryIds);
        Long deleted = redisTemplate.opsForStream().delete(StreamTopics.DLQ, entryIds.toArray(new String[0]));
        long deletedCount = deleted != null ? Math.max(0L, deleted) : 0L;
        return new AdminDlqBatchDeletePayload(entryIds.size(), deletedCount);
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
        String todayUtc = LocalDate.ofInstant(Instant.now(), ZoneOffset.UTC).toString();
        Document configDoc = mongoTemplate.findOne(
                Query.query(Criteria.where("_id").is(AdminAiBillingService.GLOBAL_CONFIG_ID)),
                Document.class,
                AdminAiBillingService.COLLECTION_CONFIG
        );
        boolean emergencyStop = configDoc != null && Boolean.TRUE.equals(configDoc.get("emergency_stop"));
        double configuredLimit = configDoc != null
                ? toDouble(configDoc.get("daily_budget_usd"), 0.0)
                : 0.0;
        boolean hasConfiguredLimit = configuredLimit > 0.0;
        double fallbackLimit = hasConfiguredLimit ? configuredLimit : DEFAULT_BUDGET_LIMIT_USD;

        Document updated = mongoTemplate.findAndModify(
                Query.query(Criteria.where("day").is(todayUtc)),
                new Update()
                        .set("circuit_open", false)
                        .set("updated_at", Instant.now()),
                FindAndModifyOptions.options().returnNew(true),
                Document.class,
                "ai_budget_daily"
        );
        if (updated == null) {
            return new AdminAiBudgetPayload(todayUtc, false, 0.0, fallbackLimit, emergencyStop);
        }
        double totalCost = toDouble(updated.get("total_cost_usd"), 0.0);
        double docLimit = toDouble(updated.get("budget_limit_usd"), 0.0);
        double resolvedLimit = hasConfiguredLimit
                ? configuredLimit
                : (docLimit > 0.0 ? docLimit : DEFAULT_BUDGET_LIMIT_USD);
        return new AdminAiBudgetPayload(
                asString(updated.get("day"), todayUtc),
                Boolean.TRUE.equals(updated.get("circuit_open")),
                totalCost,
                resolvedLimit,
                emergencyStop
        );
    }

    private AdminDlqItem toDlqItem(MapRecord<String, Object, Object> record) {
        String entryId = record.getId().getValue();
        Map<Object, Object> raw = record.getValue();
        String rawPayloadStr = asString(raw != null ? raw.get("payload") : null, null);
        JsonNode payloadNode = parseJsonNode(rawPayloadStr);

        String originStream = extractString(payloadNode, "origin_stream", raw, "origin_stream");
        String originEntryId = extractString(payloadNode, "origin_entry_id", raw, "origin_entry_id");
        String error = extractString(payloadNode, "error", raw, "error");
        int attempts = extractInt(payloadNode, "attempts", raw, "attempts", 1);
        String occurredAt = extractString(payloadNode, "occurred_at", raw, "occurred_at");
        String traceId = extractString(payloadNode, "trace_id", raw, "trace_id");
        String truncatedRawPayload = buildTruncatedRawPayload(rawPayloadStr, raw);

        return new AdminDlqItem(
                entryId,
                originStream != null ? originStream : "",
                originEntryId,
                error != null ? error : "unknown error",
                attempts,
                occurredAt,
                traceId,
                truncatedRawPayload
        );
    }

    private String buildTruncatedRawPayload(String payloadStr, Map<Object, Object> raw) {
        String candidate = payloadStr;
        if ((candidate == null || candidate.isBlank()) && raw != null && !raw.isEmpty()) {
            try {
                Map<String, Object> copy = new LinkedHashMap<>();
                raw.forEach((k, v) -> {
                    if (k != null) {
                        copy.put(k.toString(), v != null ? v.toString() : null);
                    }
                });
                candidate = objectMapper.writeValueAsString(copy);
            } catch (Exception ex) {
                candidate = raw.toString();
            }
        }
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        if (candidate.length() <= MAX_DLQ_RAW_PAYLOAD_LENGTH) {
            return candidate;
        }
        return candidate.substring(0, MAX_DLQ_RAW_PAYLOAD_LENGTH - 3) + "...";
    }

    private static List<String> normalizeBatchEntryIds(List<String> rawEntryIds) {
        if (rawEntryIds == null || rawEntryIds.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "entry_ids must not be empty");
        }
        List<String> normalized = rawEntryIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (normalized.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "entry_ids must contain at least one valid id");
        }
        if (normalized.size() > MAX_DLQ_BATCH_SIZE) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "entry_ids must contain at most " + MAX_DLQ_BATCH_SIZE + " entries"
            );
        }
        return normalized;
    }

    private Map<String, String> extractRawEnvelopeFields(JsonNode payloadNode, Map<Object, Object> raw) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (payloadNode != null && payloadNode.has("raw_envelope") && payloadNode.get("raw_envelope").isObject()) {
            JsonNode envelopeNode = payloadNode.get("raw_envelope");
            Iterator<Map.Entry<String, JsonNode>> iterator = envelopeNode.fields();
            while (iterator.hasNext()) {
                Map.Entry<String, JsonNode> entry = iterator.next();
                JsonNode val = entry.getValue();
                if (val == null || val.isNull()) {
                    continue;
                }
                if (val.isTextual()) {
                    fields.put(entry.getKey(), val.asText());
                } else if (val.isValueNode()) {
                    fields.put(entry.getKey(), val.asText());
                } else {
                    try {
                        fields.put(entry.getKey(), objectMapper.writeValueAsString(val));
                    } catch (JsonProcessingException ex) {
                        throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "failed to serialize raw_envelope field");
                    }
                }
            }
            return fields;
        }
        Object rawObj = raw != null ? raw.get("raw_envelope") : null;
        if (rawObj instanceof Map<?, ?> rawMap) {
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    fields.put(entry.getKey().toString(), entry.getValue().toString());
                }
            }
        }
        return fields;
    }

    private JsonNode parseJsonNode(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            log.debug("Failed to parse DLQ payload JSON: {}", ex.getMessage());
            return null;
        }
    }

    private long safeStreamSize(String streamKey) {
        try {
            Long size = redisTemplate.opsForStream().size(streamKey);
            return size != null ? Math.max(0L, size) : 0L;
        } catch (Exception ex) {
            log.debug("Failed to read stream size for {}: {}", streamKey, ex.getMessage());
            return 0L;
        }
    }

    static AdminSourceItem toSourceItem(Document doc) {
        return new AdminSourceItem(
                asString(doc.get("source_id"), ""),
                asString(doc.get("name"), ""),
                asString(doc.get("region"), "domestic"),
                asString(doc.get("connector_type"), "rss"),
                asString(doc.get("default_channel_key"), ""),
                Boolean.TRUE.equals(doc.get("use_proxy")),
                toInt(doc.get("max_items_per_run"), 0),
                Boolean.TRUE.equals(doc.get("enabled")),
                asString(doc.get("circuit_state"), "closed"),
                toInt(doc.get("failure_count"), 0),
                toInstant(doc.get("circuit_open_until")),
                toInstant(doc.get("last_fetched_at")),
                asString(doc.get("last_error"), null),
                asString(doc.get("base_url"), null)
        );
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

    private static String extractString(JsonNode node, String nodeKey, Map<Object, Object> raw, String rawKey) {
        if (node != null && node.hasNonNull(nodeKey)) {
            String value = node.get(nodeKey).asText();
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        if (raw != null && raw.get(rawKey) != null) {
            String value = raw.get(rawKey).toString();
            if (!value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static int extractInt(JsonNode node, String nodeKey, Map<Object, Object> raw, String rawKey, int fallback) {
        if (node != null && node.hasNonNull(nodeKey) && node.get(nodeKey).isNumber()) {
            return node.get(nodeKey).asInt();
        }
        if (raw != null && raw.get(rawKey) != null) {
            if (raw.get(rawKey) instanceof Number num) {
                return num.intValue();
            }
            try {
                return Integer.parseInt(raw.get(rawKey).toString());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, fieldName + " must not be blank");
        }
        return value.trim();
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
        return value != null ? value.toString() : fallback;
    }

    private static int toInt(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static long toLong(Object value, long fallback) {
        return value instanceof Number number ? number.longValue() : fallback;
    }

    private static double toDouble(Object value, double fallback) {
        return value instanceof Number number ? number.doubleValue() : fallback;
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof Date date) {
            return date.toInstant();
        }
        if (value instanceof String str && !str.isBlank()) {
            try {
                return Instant.parse(str);
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static final class DailyCounter {
        private long passed;
        private long blocked;
    }
}
