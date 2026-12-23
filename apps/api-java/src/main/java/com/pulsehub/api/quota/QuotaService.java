package com.pulsehub.api.quota;

import com.pulsehub.api.api.dto.QuotaItemResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.QuotaUsageDocument;
import com.pulsehub.api.repository.QuotaUsageRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Atomic per-user daily quota enforcement backed by MongoDB conditional {@code findAndModify}.
 * Guarantees zero over-issuance via the single-document {@code used < limit} predicate.
 */
@Service
public class QuotaService {

    private final MongoTemplate mongoTemplate;
    private final QuotaUsageRepository quotaUsageRepository;
    private final PulseHubProperties properties;

    public QuotaService(
            MongoTemplate mongoTemplate,
            QuotaUsageRepository quotaUsageRepository,
            PulseHubProperties properties
    ) {
        this.mongoTemplate = mongoTemplate;
        this.quotaUsageRepository = quotaUsageRepository;
        this.properties = properties;
    }

    public QuotaUsageDocument consume(String userId, String planTier, QuotaMetric metric) {
        if (userId == null || userId.isBlank()) {
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "user context missing");
        }
        String day = todayUtc();
        int limit = resolveLimit(planTier, metric);
        ensureQuotaDocInitialized(userId, day, metric.key(), limit);

        Query guardedQuery = Query.query(Criteria.where("user_id").is(userId)
                .and("day").is(day)
                .and("metric").is(metric.key())
                .and("used").lt(limit));
        Update increment = new Update()
                .inc("used", 1)
                .set("limit", limit)
                .set("updated_at", Instant.now());

        QuotaUsageDocument updated = mongoTemplate.findAndModify(
                guardedQuery,
                increment,
                FindAndModifyOptions.options().returnNew(true),
                QuotaUsageDocument.class
        );
        if (updated == null) {
            throw new PulseHubException(
                    ErrorCode.QUOTA_EXCEEDED,
                    "daily quota exceeded for " + metric.key()
            );
        }
        return updated;
    }

    public boolean refund(String userId, String day, QuotaMetric metric) {
        if (userId == null || userId.isBlank() || day == null || day.isBlank() || metric == null) {
            return false;
        }
        Query guardedQuery = Query.query(Criteria.where("user_id").is(userId)
                .and("day").is(day)
                .and("metric").is(metric.key())
                .and("used").gt(0));
        Update decrement = new Update()
                .inc("used", -1)
                .set("updated_at", Instant.now());

        QuotaUsageDocument updated = mongoTemplate.findAndModify(
                guardedQuery,
                decrement,
                FindAndModifyOptions.options().returnNew(true),
                QuotaUsageDocument.class
        );
        return updated != null;
    }

    public List<QuotaItemResponse> getTodayQuotas(String userId, String planTier) {
        String day = todayUtc();
        Map<String, QuotaUsageDocument> existingByMetric = quotaUsageRepository.findByUserIdAndDay(userId, day)
                .stream()
                .collect(Collectors.toMap(QuotaUsageDocument::metric, Function.identity(), (a, b) -> a));

        return Arrays.stream(QuotaMetric.values())
                .map(metric -> {
                    QuotaUsageDocument doc = existingByMetric.get(metric.key());
                    int limit = resolveLimit(planTier, metric);
                    int used = doc != null ? doc.used() : 0;
                    return new QuotaItemResponse(metric.key(), used, limit, day);
                })
                .toList();
    }

    public int getRadarLimit(String planTier) {
        return properties.quotas().forPlan(planTier).radarLimit();
    }

    public int resolveLimit(String planTier, QuotaMetric metric) {
        PulseHubProperties.TierQuota tierQuota = properties.quotas().forPlan(planTier);
        return switch (metric) {
            case RADAR_MATCHES -> tierQuota.radarMatches();
            case WEBHOOK_PUSHES -> tierQuota.webhookPushes();
            case EXPORTS -> tierQuota.exports();
            case API_REQUESTS -> tierQuota.apiRequests();
            case AI_QA -> tierQuota.aiQaPerDay();
            case RADAR_DIGESTS -> tierQuota.radarDigestsPerDay();
        };
    }

    private void ensureQuotaDocInitialized(String userId, String day, String metricKey, int limit) {
        Query identityQuery = Query.query(Criteria.where("user_id").is(userId)
                .and("day").is(day)
                .and("metric").is(metricKey));
        Update initUpdate = new Update()
                .setOnInsert("user_id", userId)
                .setOnInsert("day", day)
                .setOnInsert("metric", metricKey)
                .setOnInsert("used", 0)
                .setOnInsert("limit", limit)
                .setOnInsert("updated_at", Instant.now())
                .setOnInsert("schema_version", QuotaUsageDocument.CURRENT_SCHEMA_VERSION);
        try {
            mongoTemplate.upsert(identityQuery, initUpdate, QuotaUsageDocument.class);
        } catch (DuplicateKeyException ignored) {
            // Concurrent initializer won the insert race; proceed to guarded findAndModify.
        }
    }

    static String todayUtc() {
        return LocalDate.now(ZoneOffset.UTC).toString();
    }
}
