package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminAiBillingPeriodSummaryDto;
import com.pulsehub.api.api.dto.AdminAiBillingResponse;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigPayload;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminAiDailyBillingItemDto;
import com.pulsehub.api.api.dto.AdminAiEmergencyStopRequest;
import com.pulsehub.api.api.dto.AdminAiOperationBreakdownDto;
import com.pulsehub.api.api.dto.AdminAiUnitEconomicsDto;
import com.pulsehub.api.api.dto.AdminAiUnitEconomicsDto.OperationUnitCostDto;
import com.pulsehub.api.api.dto.AdminAiUnitEconomicsDto.ProStressTestDto;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bson.Document;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Manages global AI budget configuration, emergency-stop state, and UTC daily/operation billing ledgers.
 */
@Service
public class AdminAiBillingService {

    public static final String COLLECTION_CONFIG = "ai_budget_config";
    public static final String COLLECTION_DAILY = "ai_budget_daily";
    public static final String COLLECTION_USERS = "users";
    public static final String COLLECTION_PLAN_ORDERS = "plan_orders";
    public static final String GLOBAL_CONFIG_ID = "global";
    public static final String SCHEMA_VERSION = "1.0";

    public static final double DEFAULT_DAILY_BUDGET_USD = 5.0;
    public static final long DEFAULT_DAILY_TOKEN_LIMIT = 2_000_000L;
    public static final double DEFAULT_PROMPT_USD_PER_1M = 0.27;
    public static final double DEFAULT_COMPLETION_USD_PER_1M = 1.10;
    public static final double DEFAULT_USD_TO_CNY_RATE = 7.20;
    public static final double PRO_MONTHLY_PRICE_CNY = 29.0;

    private static final int DEFAULT_PRO_DAILY_AI_QA_LIMIT = 200;
    private static final int DEFAULT_PRO_DAILY_RADAR_DIGEST_LIMIT = 100;
    private static final List<String> UNIT_COST_OPERATION_ORDER = List.of(
            "ai_qa",
            "radar_digest",
            "intel_report",
            "stage1_screen",
            "stage2_summary"
    );

    private static final int MAX_BILLING_DAYS = 90;
    private static final int MAX_REASON_LENGTH = 120;

    private static final Map<String, String> CANONICAL_OPERATION_LABELS = createCanonicalLabels();

    private final MongoTemplate mongoTemplate;
    private final PulseHubProperties properties;

    @Autowired
    public AdminAiBillingService(
            MongoTemplate mongoTemplate,
            ObjectProvider<PulseHubProperties> propertiesProvider
    ) {
        this(mongoTemplate, propertiesProvider != null ? propertiesProvider.getIfAvailable() : null);
    }

    public AdminAiBillingService(MongoTemplate mongoTemplate) {
        this(mongoTemplate, (PulseHubProperties) null);
    }

    public AdminAiBillingService(MongoTemplate mongoTemplate, PulseHubProperties properties) {
        this.mongoTemplate = mongoTemplate;
        this.properties = properties;
    }

    public AdminAiBudgetConfigPayload getConfig() {
        return findStoredConfig().orElseGet(AdminAiBillingService::defaultConfig);
    }

    public com.pulsehub.api.api.dto.AdminAiBudgetPayload resetAiBudgetCircuit() {
        String todayUtc = LocalDate.ofInstant(Instant.now(), ZoneOffset.UTC).toString();
        Document configDoc = mongoTemplate.findOne(
                Query.query(Criteria.where("_id").is(GLOBAL_CONFIG_ID)),
                Document.class,
                COLLECTION_CONFIG
        );
        boolean emergencyStop = configDoc != null && Boolean.TRUE.equals(configDoc.get("emergency_stop"));
        double configuredLimit = configDoc != null
                ? toDouble(configDoc.get("daily_budget_usd"), 0.0)
                : 0.0;
        boolean hasConfiguredLimit = configuredLimit > 0.0;
        double fallbackLimit = hasConfiguredLimit ? configuredLimit : DEFAULT_DAILY_BUDGET_USD;

        Document updated = mongoTemplate.findAndModify(
                Query.query(Criteria.where("day").is(todayUtc)),
                new Update()
                        .set("circuit_open", false)
                        .set("updated_at", Instant.now()),
                FindAndModifyOptions.options().returnNew(true),
                Document.class,
                COLLECTION_DAILY
        );
        if (updated == null) {
            return new com.pulsehub.api.api.dto.AdminAiBudgetPayload(
                    todayUtc, false, 0.0, fallbackLimit, emergencyStop);
        }
        double totalCost = toDouble(updated.get("total_cost_usd"), 0.0);
        double docLimit = toDouble(updated.get("budget_limit_usd"), 0.0);
        double resolvedLimit = hasConfiguredLimit
                ? configuredLimit
                : (docLimit > 0.0 ? docLimit : DEFAULT_DAILY_BUDGET_USD);
        return new com.pulsehub.api.api.dto.AdminAiBudgetPayload(
                asString(updated.get("day"), todayUtc),
                Boolean.TRUE.equals(updated.get("circuit_open")),
                totalCost,
                resolvedLimit,
                emergencyStop
        );
    }

    /**
     * Reads the persisted global config document if present, without synthesizing defaults when absent.
     */
    public Optional<AdminAiBudgetConfigPayload> findStoredConfig() {
        if (mongoTemplate == null) {
            return Optional.empty();
        }
        Document doc = mongoTemplate.findOne(
                Query.query(Criteria.where("_id").is(GLOBAL_CONFIG_ID)),
                Document.class,
                COLLECTION_CONFIG
        );
        if (doc == null) {
            return Optional.empty();
        }
        return Optional.of(toConfigPayload(doc));
    }

    public AdminAiBillingResponse getBilling(int rawDays) {
        validateRange(rawDays, 1, MAX_BILLING_DAYS, "days");

        Optional<AdminAiBudgetConfigPayload> storedConfig = findStoredConfig();
        boolean hasStoredConfig = storedConfig.isPresent();
        AdminAiBudgetConfigPayload config = storedConfig.orElseGet(AdminAiBillingService::defaultConfig);
        LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);
        LocalDate startDay = todayUtc.minusDays(rawDays - 1L);
        String startStr = startDay.toString();
        String todayStr = todayUtc.toString();

        Map<String, Document> docsByDay = new HashMap<>();
        if (mongoTemplate != null) {
            Query query = Query.query(Criteria.where("day").gte(startStr).lte(todayStr))
                    .with(Sort.by(Sort.Direction.ASC, "day"));
            List<Document> docs = mongoTemplate.find(query, Document.class, COLLECTION_DAILY);
            if (docs != null) {
                for (Document doc : docs) {
                    String dayKey = asString(doc.get("day"), null);
                    if (dayKey != null) {
                        docsByDay.put(dayKey, doc);
                    }
                }
            }
        }

        List<AdminAiDailyBillingItemDto> daily = new ArrayList<>(rawDays);
        Map<String, OperationAccumulator> periodOps = createOperationAccumulators();
        long periodCalls = 0L;
        long periodPromptTokens = 0L;
        long periodCompletionTokens = 0L;
        long periodTotalTokens = 0L;
        double periodCostUsdRaw = 0.0;
        long periodBlockedCount = 0L;

        for (int i = 0; i < rawDays; i++) {
            String dayStr = startDay.plusDays(i).toString();
            boolean isToday = dayStr.equals(todayStr);
            Document doc = docsByDay.get(dayStr);

            DayBuildResult dayResult = buildDailyItem(dayStr, doc, config, isToday, hasStoredConfig);
            daily.add(dayResult.item());

            periodCalls += dayResult.item().callCount();
            periodPromptTokens += dayResult.item().promptTokens();
            periodCompletionTokens += dayResult.item().completionTokens();
            periodTotalTokens += dayResult.item().totalTokens();
            periodCostUsdRaw += dayResult.rawCostUsd();
            periodBlockedCount += dayResult.item().blockedCount();
            mergeOperationAccumulators(periodOps, dayResult.opMap());
        }

        AdminAiDailyBillingItemDto todayItem = daily.get(daily.size() - 1);
        double periodCostUsd = round6(periodCostUsdRaw);
        double periodCostCny = round4(periodCostUsdRaw * config.usdToCnyRate());
        List<AdminAiOperationBreakdownDto> periodBreakdown = buildBreakdownList(
                periodOps,
                periodTotalTokens,
                config.usdToCnyRate()
        );

        AdminAiBillingPeriodSummaryDto periodSummary = new AdminAiBillingPeriodSummaryDto(
                periodCalls,
                periodPromptTokens,
                periodCompletionTokens,
                periodTotalTokens,
                periodCostUsd,
                periodCostCny,
                periodBlockedCount,
                periodBreakdown
        );

        Instant periodStart = startDay.atStartOfDay(ZoneOffset.UTC).toInstant();
        AdminAiUnitEconomicsDto unitEconomics = buildUnitEconomics(
                rawDays,
                periodStart,
                periodOps,
                periodCostCny,
                config
        );

        return new AdminAiBillingResponse(config, todayItem, rawDays, periodSummary, daily, unitEconomics);
    }

    public AdminAiBudgetConfigPayload updateConfig(AuthenticatedUser admin, AdminAiBudgetConfigUpdateRequest req) {
        if (req == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "request body must not be null");
        }
        double dailyBudgetUsd = validateFiniteRange(req.dailyBudgetUsd(), 0.01, 10000.0, "daily_budget_usd");
        long dailyTokenLimit = validateLongRange(req.dailyTokenLimit(), 1000L, 1_000_000_000L, "daily_token_limit");
        double promptUsdPer1m = validateFiniteRange(req.promptUsdPer1m(), 0.0, 1000.0, "prompt_usd_per_1m");
        double completionUsdPer1m = validateFiniteRange(req.completionUsdPer1m(), 0.0, 1000.0, "completion_usd_per_1m");
        double usdToCnyRate = validateFiniteRange(req.usdToCnyRate(), 1.0, 50.0, "usd_to_cny_rate");

        Instant now = Instant.now();
        String updatedBy = resolveOperatorIdentity(admin);

        Update update = new Update()
                .set("daily_budget_usd", dailyBudgetUsd)
                .set("daily_token_limit", dailyTokenLimit)
                .set("prompt_usd_per_1m", promptUsdPer1m)
                .set("completion_usd_per_1m", completionUsdPer1m)
                .set("usd_to_cny_rate", usdToCnyRate)
                .set("updated_by", updatedBy)
                .set("updated_at", now)
                .set("schema_version", SCHEMA_VERSION)
                .setOnInsert("emergency_stop", false)
                .setOnInsert("emergency_stop_reason", null);

        Document updated = mongoTemplate.findAndModify(
                Query.query(Criteria.where("_id").is(GLOBAL_CONFIG_ID)),
                update,
                FindAndModifyOptions.options().upsert(true).returnNew(true),
                Document.class,
                COLLECTION_CONFIG
        );

        syncTodayDailyLimits(dailyBudgetUsd, dailyTokenLimit, now);

        if (updated != null) {
            return toConfigPayload(updated);
        }
        return new AdminAiBudgetConfigPayload(
                dailyBudgetUsd,
                dailyTokenLimit,
                promptUsdPer1m,
                completionUsdPer1m,
                usdToCnyRate,
                false,
                null,
                updatedBy,
                now
        );
    }

    public AdminAiBudgetConfigPayload setEmergencyStop(AuthenticatedUser admin, AdminAiEmergencyStopRequest req) {
        if (req == null || req.enabled() == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "enabled must not be null");
        }
        boolean enabled = req.enabled();
        String normalizedReason = normalizeReason(enabled, req.reason());
        Instant now = Instant.now();
        String updatedBy = resolveOperatorIdentity(admin);

        Update update = new Update()
                .set("emergency_stop", enabled)
                .set("emergency_stop_reason", normalizedReason)
                .set("updated_by", updatedBy)
                .set("updated_at", now)
                .set("schema_version", SCHEMA_VERSION)
                .setOnInsert("daily_budget_usd", DEFAULT_DAILY_BUDGET_USD)
                .setOnInsert("daily_token_limit", DEFAULT_DAILY_TOKEN_LIMIT)
                .setOnInsert("prompt_usd_per_1m", DEFAULT_PROMPT_USD_PER_1M)
                .setOnInsert("completion_usd_per_1m", DEFAULT_COMPLETION_USD_PER_1M)
                .setOnInsert("usd_to_cny_rate", DEFAULT_USD_TO_CNY_RATE);

        Document updated = mongoTemplate.findAndModify(
                Query.query(Criteria.where("_id").is(GLOBAL_CONFIG_ID)),
                update,
                FindAndModifyOptions.options().upsert(true).returnNew(true),
                Document.class,
                COLLECTION_CONFIG
        );

        if (updated != null) {
            return toConfigPayload(updated);
        }
        return new AdminAiBudgetConfigPayload(
                DEFAULT_DAILY_BUDGET_USD,
                DEFAULT_DAILY_TOKEN_LIMIT,
                DEFAULT_PROMPT_USD_PER_1M,
                DEFAULT_COMPLETION_USD_PER_1M,
                DEFAULT_USD_TO_CNY_RATE,
                enabled,
                normalizedReason,
                updatedBy,
                now
        );
    }

    public static AdminAiBudgetConfigPayload defaultConfig() {
        return new AdminAiBudgetConfigPayload(
                DEFAULT_DAILY_BUDGET_USD,
                DEFAULT_DAILY_TOKEN_LIMIT,
                DEFAULT_PROMPT_USD_PER_1M,
                DEFAULT_COMPLETION_USD_PER_1M,
                DEFAULT_USD_TO_CNY_RATE,
                false,
                null,
                null,
                null
        );
    }

    private void syncTodayDailyLimits(double dailyBudgetUsd, long dailyTokenLimit, Instant now) {
        String todayUtc = LocalDate.ofInstant(now, ZoneOffset.UTC).toString();
        Query todayQuery = Query.query(Criteria.where("day").is(todayUtc));
        Document todayDoc = mongoTemplate.findOne(todayQuery, Document.class, COLLECTION_DAILY);
        if (todayDoc == null) {
            return;
        }
        double usedUsd = Math.max(0.0, toDouble(todayDoc.get("total_cost_usd"), 0.0));
        long usedTokens = Math.max(0L, toLong(todayDoc.get("total_tokens"), 0L));
        boolean circuitOpen = usedUsd >= dailyBudgetUsd || usedTokens >= dailyTokenLimit;

        Update dailyUpdate = new Update()
                .set("budget_limit_usd", dailyBudgetUsd)
                .set("token_limit", dailyTokenLimit)
                .set("circuit_open", circuitOpen)
                .set("updated_at", now);
        mongoTemplate.updateFirst(todayQuery, dailyUpdate, COLLECTION_DAILY);
    }

    private DayBuildResult buildDailyItem(
            String dayStr,
            Document doc,
            AdminAiBudgetConfigPayload config,
            boolean isToday,
            boolean hasStoredConfig
    ) {
        Map<String, OperationAccumulator> opMap = createOperationAccumulators();
        if (doc == null) {
            List<AdminAiOperationBreakdownDto> breakdown = buildBreakdownList(opMap, 0L, config.usdToCnyRate());
            AdminAiDailyBillingItemDto item = new AdminAiDailyBillingItemDto(
                    dayStr,
                    0L,
                    0L,
                    0L,
                    0L,
                    0.0,
                    0.0,
                    config.dailyBudgetUsd(),
                    config.dailyTokenLimit(),
                    false,
                    isToday && config.emergencyStop(),
                    0L,
                    breakdown
            );
            return new DayBuildResult(item, 0.0, opMap);
        }

        long callCount = Math.max(0L, toLong(doc.get("call_count"), 0L));
        long promptTokens = Math.max(0L, toLong(doc.get("prompt_tokens"), 0L));
        long completionTokens = Math.max(0L, toLong(doc.get("completion_tokens"), 0L));
        long totalTokens = Math.max(0L, toLong(doc.get("total_tokens"), promptTokens + completionTokens));
        double rawCostUsd = Math.max(0.0, toDouble(doc.get("total_cost_usd"), 0.0));
        double totalCostUsd = round6(rawCostUsd);
        double totalCostCny = round4(rawCostUsd * config.usdToCnyRate());

        double docBudgetLimit = toDouble(doc.get("budget_limit_usd"), 0.0);
        double budgetLimitUsd = (isToday && hasStoredConfig)
                ? config.dailyBudgetUsd()
                : (docBudgetLimit > 0.0 ? docBudgetLimit : config.dailyBudgetUsd());

        long docTokenLimit = toLong(doc.get("token_limit"), 0L);
        long tokenLimit = (isToday && hasStoredConfig)
                ? config.dailyTokenLimit()
                : (docTokenLimit > 0L ? docTokenLimit : config.dailyTokenLimit());

        boolean circuitOpen = Boolean.TRUE.equals(doc.get("circuit_open"));
        boolean effectiveBlocked = circuitOpen || (isToday && config.emergencyStop());
        long blockedCount = Math.max(0L, toLong(doc.get("blocked_count"), 0L));

        extractBreakdown(doc.get("breakdown"), opMap);
        List<AdminAiOperationBreakdownDto> breakdown = buildBreakdownList(opMap, totalTokens, config.usdToCnyRate());

        AdminAiDailyBillingItemDto item = new AdminAiDailyBillingItemDto(
                dayStr,
                callCount,
                promptTokens,
                completionTokens,
                totalTokens,
                totalCostUsd,
                totalCostCny,
                budgetLimitUsd,
                tokenLimit,
                circuitOpen,
                effectiveBlocked,
                blockedCount,
                breakdown
        );
        return new DayBuildResult(item, rawCostUsd, opMap);
    }

    private static void extractBreakdown(Object rawBreakdown, Map<String, OperationAccumulator> opMap) {
        if (!(rawBreakdown instanceof Map<?, ?> breakdownMap)) {
            return;
        }
        for (Map.Entry<?, ?> entry : breakdownMap.entrySet()) {
            if (entry.getKey() == null || !(entry.getValue() instanceof Map<?, ?> opDoc)) {
                continue;
            }
            String rawKey = entry.getKey().toString();
            String canonicalOp = CANONICAL_OPERATION_LABELS.containsKey(rawKey) ? rawKey : "other";
            OperationAccumulator acc = opMap.get(canonicalOp);
            if (acc == null) {
                continue;
            }
            long calls = Math.max(0L, toLong(opDoc.get("calls"), 0L));
            long prompt = Math.max(0L, toLong(opDoc.get("prompt_tokens"), 0L));
            long completion = Math.max(0L, toLong(opDoc.get("completion_tokens"), 0L));
            long total = Math.max(0L, toLong(opDoc.get("total_tokens"), prompt + completion));
            double costUsd = Math.max(0.0, toDouble(opDoc.get("cost_usd"), 0.0));

            acc.calls += calls;
            acc.promptTokens += prompt;
            acc.completionTokens += completion;
            acc.totalTokens += total;
            acc.costUsd += costUsd;
        }
    }

    private static List<AdminAiOperationBreakdownDto> buildBreakdownList(
            Map<String, OperationAccumulator> opMap,
            long dayOrPeriodTotalTokens,
            double usdToCnyRate
    ) {
        List<AdminAiOperationBreakdownDto> result = new ArrayList<>(CANONICAL_OPERATION_LABELS.size() + 1);
        for (Map.Entry<String, String> entry : CANONICAL_OPERATION_LABELS.entrySet()) {
            String op = entry.getKey();
            OperationAccumulator acc = opMap.get(op);
            result.add(toBreakdownDto(op, entry.getValue(), acc, dayOrPeriodTotalTokens, usdToCnyRate));
        }
        OperationAccumulator other = opMap.get("other");
        if (other != null && (other.calls > 0L || other.totalTokens > 0L)) {
            result.add(toBreakdownDto("other", "其他", other, dayOrPeriodTotalTokens, usdToCnyRate));
        }
        return result;
    }

    private static AdminAiOperationBreakdownDto toBreakdownDto(
            String operation,
            String label,
            OperationAccumulator acc,
            long denominatorTokens,
            double usdToCnyRate
    ) {
        double costUsd = round6(acc.costUsd);
        double costCny = round4(acc.costUsd * usdToCnyRate);
        double sharePct = denominatorTokens > 0L
                ? round1((acc.totalTokens * 100.0) / denominatorTokens)
                : 0.0;
        return new AdminAiOperationBreakdownDto(
                operation,
                label,
                acc.calls,
                acc.promptTokens,
                acc.completionTokens,
                acc.totalTokens,
                costUsd,
                costCny,
                sharePct
        );
    }

    private static AdminAiBudgetConfigPayload toConfigPayload(Document doc) {
        double dailyBudgetUsd = positiveOrDefault(doc.get("daily_budget_usd"), DEFAULT_DAILY_BUDGET_USD);
        long dailyTokenLimit = positiveLongOrDefault(doc.get("daily_token_limit"), DEFAULT_DAILY_TOKEN_LIMIT);
        double promptUsdPer1m = nonNegativeOrDefault(doc.get("prompt_usd_per_1m"), DEFAULT_PROMPT_USD_PER_1M);
        double completionUsdPer1m = nonNegativeOrDefault(doc.get("completion_usd_per_1m"), DEFAULT_COMPLETION_USD_PER_1M);
        double usdToCnyRate = positiveOrDefault(doc.get("usd_to_cny_rate"), DEFAULT_USD_TO_CNY_RATE);
        boolean emergencyStop = Boolean.TRUE.equals(doc.get("emergency_stop"));
        String reason = asString(doc.get("emergency_stop_reason"), null);
        String updatedBy = asString(doc.get("updated_by"), null);
        Instant updatedAt = toInstant(doc.get("updated_at"));
        return new AdminAiBudgetConfigPayload(
                dailyBudgetUsd,
                dailyTokenLimit,
                promptUsdPer1m,
                completionUsdPer1m,
                usdToCnyRate,
                emergencyStop,
                reason,
                updatedBy,
                updatedAt
        );
    }

    private static Map<String, String> createCanonicalLabels() {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("stage1_screen", "Stage-1 合规审校");
        labels.put("stage2_summary", "Stage-2 事件综述");
        labels.put("ai_qa", "AI 问答");
        labels.put("radar_digest", "主题简报");
        labels.put("intel_report", "专题研报");
        return Collections.unmodifiableMap(labels);
    }

    private static Map<String, OperationAccumulator> createOperationAccumulators() {
        Map<String, OperationAccumulator> map = new LinkedHashMap<>();
        for (String op : CANONICAL_OPERATION_LABELS.keySet()) {
            map.put(op, new OperationAccumulator());
        }
        map.put("other", new OperationAccumulator());
        return map;
    }

    private static void mergeOperationAccumulators(
            Map<String, OperationAccumulator> target,
            Map<String, OperationAccumulator> source
    ) {
        for (Map.Entry<String, OperationAccumulator> entry : target.entrySet()) {
            OperationAccumulator src = source.get(entry.getKey());
            if (src != null) {
                entry.getValue().calls += src.calls;
                entry.getValue().promptTokens += src.promptTokens;
                entry.getValue().completionTokens += src.completionTokens;
                entry.getValue().totalTokens += src.totalTokens;
                entry.getValue().costUsd += src.costUsd;
            }
        }
    }

    private static String normalizeReason(boolean enabled, String rawReason) {
        if (!enabled || rawReason == null || rawReason.isBlank()) {
            return null;
        }
        String trimmed = rawReason.trim();
        return trimmed.length() > MAX_REASON_LENGTH ? trimmed.substring(0, MAX_REASON_LENGTH) : trimmed;
    }

    private static String resolveOperatorIdentity(AuthenticatedUser admin) {
        if (admin == null) {
            return "admin";
        }
        if (admin.email() != null && !admin.email().isBlank()) {
            return admin.email();
        }
        if (admin.userId() != null && !admin.userId().isBlank()) {
            return admin.userId();
        }
        return "admin";
    }

    private static void validateRange(int value, int min, int max, String fieldName) {
        if (value < min || value > max) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    fieldName + " must be between " + min + " and " + max
            );
        }
    }

    private static double validateFiniteRange(Double value, double min, double max, String fieldName) {
        if (value == null || !Double.isFinite(value) || value < min || value > max) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    fieldName + " must be between " + min + " and " + max
            );
        }
        return value;
    }

    private static long validateLongRange(Long value, long min, long max, String fieldName) {
        if (value == null || value < min || value > max) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    fieldName + " must be between " + min + " and " + max
            );
        }
        return value;
    }

    private static double positiveOrDefault(Object value, double fallback) {
        double parsed = toDouble(value, fallback);
        return Double.isFinite(parsed) && parsed > 0.0 ? parsed : fallback;
    }

    private static double nonNegativeOrDefault(Object value, double fallback) {
        double parsed = toDouble(value, fallback);
        return Double.isFinite(parsed) && parsed >= 0.0 ? parsed : fallback;
    }

    private static long positiveLongOrDefault(Object value, long fallback) {
        long parsed = toLong(value, fallback);
        return parsed > 0L ? parsed : fallback;
    }

    private AdminAiUnitEconomicsDto buildUnitEconomics(
            int periodDays,
            Instant periodStart,
            Map<String, OperationAccumulator> periodOps,
            double periodCostCny,
            AdminAiBudgetConfigPayload config
    ) {
        double usdToCnyRate = config.usdToCnyRate();
        List<OperationUnitCostDto> operationUnitCosts = new ArrayList<>(UNIT_COST_OPERATION_ORDER.size());
        Map<String, OperationUnitCostDto> unitCostByOp = new HashMap<>();
        for (String op : UNIT_COST_OPERATION_ORDER) {
            OperationAccumulator acc = periodOps.get(op);
            long calls = acc != null ? acc.calls : 0L;
            long avgTokens = calls > 0L ? Math.round((double) acc.totalTokens / calls) : 0L;
            double avgUsd = calls > 0L ? round6(acc.costUsd / calls) : 0.0;
            double avgCny = calls > 0L ? round6((acc.costUsd * usdToCnyRate) / calls) : 0.0;
            String label = CANONICAL_OPERATION_LABELS.getOrDefault(op, op);
            OperationUnitCostDto dto = new OperationUnitCostDto(op, label, calls, avgTokens, avgUsd, avgCny);
            operationUnitCosts.add(dto);
            unitCostByOp.put(op, dto);
        }

        long activeProUsers = countActiveProUsers(Instant.now());
        double totalReferenceRevenueCny = sumPeriodReferenceRevenueCny(periodStart);
        double netMarginCny = round4(totalReferenceRevenueCny - periodCostCny);

        OperationUnitCostDto qaUnit = unitCostByOp.get("ai_qa");
        OperationUnitCostDto digestUnit = unitCostByOp.get("radar_digest");
        OperationUnitCostDto reportUnit = unitCostByOp.get("intel_report");

        boolean hasObservedUserOps = (qaUnit != null && qaUnit.calls() > 0L)
                || (digestUnit != null && digestUnit.calls() > 0L)
                || (reportUnit != null && reportUnit.calls() > 0L);
        String costBasis = hasObservedUserOps ? "observed" : "theoretical_baseline";

        double qaUnitCostCny = (qaUnit != null && qaUnit.calls() > 0L)
                ? qaUnit.avgCostCnyPerCall()
                : theoreticalUnitCostCny(1500, 500, config);
        double digestUnitCostCny = (digestUnit != null && digestUnit.calls() > 0L)
                ? digestUnit.avgCostCnyPerCall()
                : theoreticalUnitCostCny(2200, 700, config);
        double reportUnitCostCny = (reportUnit != null && reportUnit.calls() > 0L)
                ? reportUnit.avgCostCnyPerCall()
                : theoreticalUnitCostCny(3500, 1200, config);

        int dailyAiQaLimit = DEFAULT_PRO_DAILY_AI_QA_LIMIT;
        int dailyRadarDigestLimit = DEFAULT_PRO_DAILY_RADAR_DIGEST_LIMIT;
        if (properties != null && properties.quotas() != null && properties.quotas().pro() != null) {
            dailyAiQaLimit = properties.quotas().pro().aiQaPerDay();
            dailyRadarDigestLimit = properties.quotas().pro().radarDigestsPerDay();
        }

        double typicalMonthlyCostCny = round4(150 * qaUnitCostCny + 30 * digestUnitCostCny + 8 * reportUnitCostCny);
        double typicalGrossMarginPct = round2(((PRO_MONTHLY_PRICE_CNY - typicalMonthlyCostCny) / PRO_MONTHLY_PRICE_CNY) * 100.0);
        double fullLoadMonthlyCostCny = round4(
                dailyAiQaLimit * 30L * qaUnitCostCny + dailyRadarDigestLimit * 30L * digestUnitCostCny
        );
        double fullLoadGrossMarginPct = round2(((PRO_MONTHLY_PRICE_CNY - fullLoadMonthlyCostCny) / PRO_MONTHLY_PRICE_CNY) * 100.0);

        ProStressTestDto stressTest = new ProStressTestDto(
                PRO_MONTHLY_PRICE_CNY,
                dailyAiQaLimit,
                dailyRadarDigestLimit,
                qaUnitCostCny,
                digestUnitCostCny,
                reportUnitCostCny,
                typicalMonthlyCostCny,
                typicalGrossMarginPct,
                fullLoadMonthlyCostCny,
                fullLoadGrossMarginPct
        );

        return new AdminAiUnitEconomicsDto(
                periodDays,
                PRO_MONTHLY_PRICE_CNY,
                activeProUsers,
                totalReferenceRevenueCny,
                periodCostCny,
                netMarginCny,
                costBasis,
                operationUnitCosts,
                stressTest
        );
    }

    private long countActiveProUsers(Instant now) {
        if (mongoTemplate == null) {
            return 0L;
        }
        Query query = Query.query(new Criteria().andOperator(
                Criteria.where("status").is("active"),
                Criteria.where("plan_tier").is(EffectivePlanService.PLAN_PRO),
                new Criteria().orOperator(
                        Criteria.where("plan_expires_at").is(null),
                        Criteria.where("plan_expires_at").gt(Date.from(now))
                )
        ));
        return Math.max(0L, mongoTemplate.count(query, COLLECTION_USERS));
    }

    private double sumPeriodReferenceRevenueCny(Instant periodStart) {
        if (mongoTemplate == null) {
            return 0.0;
        }
        // Partial projection MUST map to org.bson.Document (database-guidelines §1.4).
        Query revenueQuery = Query.query(Criteria.where("created_at").gte(Date.from(periodStart)));
        revenueQuery.fields().include("reference_price_cny");
        List<Document> orderDocs = mongoTemplate.find(revenueQuery, Document.class, COLLECTION_PLAN_ORDERS);
        if (orderDocs == null || orderDocs.isEmpty()) {
            return 0.0;
        }
        double sum = 0.0;
        for (Document doc : orderDocs) {
            double price = toDouble(doc.get("reference_price_cny"), 0.0);
            if (Double.isFinite(price) && price > 0.0) {
                sum += price;
            }
        }
        return round4(sum);
    }

    private static double theoreticalUnitCostCny(int promptTokens, int completionTokens, AdminAiBudgetConfigPayload config) {
        double costUsd = (promptTokens * config.promptUsdPer1m() + completionTokens * config.completionUsdPer1m())
                / 1_000_000.0;
        return round6(costUsd * config.usdToCnyRate());
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    private static double round6(double value) {
        return Math.round(value * 1_000_000.0) / 1_000_000.0;
    }

    private static String asString(Object value, String fallback) {
        return com.pulsehub.api.common.BsonDocumentUtils.asString(value, fallback);
    }

    private static long toLong(Object value, long fallback) {
        return com.pulsehub.api.common.BsonDocumentUtils.toLong(value, fallback);
    }

    private static double toDouble(Object value, double fallback) {
        return com.pulsehub.api.common.BsonDocumentUtils.toDouble(value, fallback);
    }

    private static Instant toInstant(Object value) {
        return com.pulsehub.api.common.BsonDocumentUtils.toInstant(value);
    }

    private static final class OperationAccumulator {
        private long calls;
        private long promptTokens;
        private long completionTokens;
        private long totalTokens;
        private double costUsd;
    }

    private record DayBuildResult(
            AdminAiDailyBillingItemDto item,
            double rawCostUsd,
            Map<String, OperationAccumulator> opMap
    ) {
    }
}
