package com.pulsehub.api.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.result.DeleteResult;
import com.pulsehub.api.api.dto.AdminChannelCreateRequest;
import com.pulsehub.api.api.dto.AdminChannelItem;
import com.pulsehub.api.api.dto.AdminChannelPatchRequest;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminSourceCreateRequest;
import com.pulsehub.api.api.dto.AdminSourceDeletePayload;
import com.pulsehub.api.api.dto.AdminSourceItem;
import com.pulsehub.api.api.dto.AdminSourcePatchRequest;
import com.pulsehub.api.api.dto.AdminSourceTestPayload;
import com.pulsehub.api.common.BsonDocumentUtils;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.ChannelDocument;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.messaging.OpsCommandPublisher.PublishedOpsCommand;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.ChannelRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.SourceUrlValidator;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Administrative CRUD & SSRF-safe connectivity testing for {@code sources} and {@code channels}.
 */
@Service
public class AdminSourceChannelService {

    public static final String SCHEMA_VERSION = "1.0";
    private static final Logger log = LoggerFactory.getLogger(AdminSourceChannelService.class);
    private static final Set<String> VALID_REGIONS = Set.of("domestic", "overseas");
    private static final Set<String> VALID_CONNECTOR_TYPES = Set.of(
            "rss", "eastmoney_json", "qstheory_html", "xinhua_html"
    );
    private static final String LOCKED_COMPLIANCE_CHANNEL = "business_industry";
    private static final Duration CACHE_VERSION_TTL = Duration.ofHours(24);
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(8);
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;

    private static final Pattern RSS_ITEM_PATTERN = Pattern.compile("<(?:item|entry)(?:\\s|>)", Pattern.CASE_INSENSITIVE);
    private static final Pattern QS_LINK_PATTERN = Pattern.compile("/c\\.html", Pattern.CASE_INSENSITIVE);
    private static final Pattern XINHUA_LINK_PATTERN = Pattern.compile(
            "news\\.cn/politics/20\\d{6}/|/20\\d{6}/[a-zA-Z0-9_-]+/c\\.html",
            Pattern.CASE_INSENSITIVE
    );

    private final MongoTemplate mongoTemplate;
    private final ChannelRepository channelRepository;
    private final StringRedisTemplate redisTemplate;
    private final SlidingWindowRateLimiter rateLimiter;
    private final SourceUrlValidator sourceUrlValidator;
    private final AdminAuditLogService auditLogService;
    private final OpsCommandPublisher opsCommandPublisher;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final ComplianceLexiconService complianceLexiconService;

    @Autowired
    public AdminSourceChannelService(
            MongoTemplate mongoTemplate,
            ChannelRepository channelRepository,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectProvider<SlidingWindowRateLimiter> rateLimiterProvider,
            SourceUrlValidator sourceUrlValidator,
            ObjectProvider<AdminAuditLogService> auditLogServiceProvider,
            ObjectProvider<OpsCommandPublisher> opsCommandPublisherProvider,
            ObjectMapper objectMapper,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                mongoTemplate,
                channelRepository,
                redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null,
                rateLimiterProvider != null ? rateLimiterProvider.getIfAvailable() : null,
                sourceUrlValidator,
                auditLogServiceProvider != null ? auditLogServiceProvider.getIfAvailable() : null,
                opsCommandPublisherProvider != null ? opsCommandPublisherProvider.getIfAvailable() : null,
                objectMapper,
                HttpClient.newBuilder()
                        .connectTimeout(TEST_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build(),
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null
        );
    }

    public AdminSourceChannelService(
            MongoTemplate mongoTemplate,
            ChannelRepository channelRepository,
            StringRedisTemplate redisTemplate,
            SlidingWindowRateLimiter rateLimiter,
            SourceUrlValidator sourceUrlValidator,
            AdminAuditLogService auditLogService,
            OpsCommandPublisher opsCommandPublisher,
            ObjectMapper objectMapper,
            HttpClient httpClient
    ) {
        this(
                mongoTemplate,
                channelRepository,
                redisTemplate,
                rateLimiter,
                sourceUrlValidator,
                auditLogService,
                opsCommandPublisher,
                objectMapper,
                httpClient,
                (ComplianceLexiconService) null
        );
    }

    public AdminSourceChannelService(
            MongoTemplate mongoTemplate,
            ChannelRepository channelRepository,
            StringRedisTemplate redisTemplate,
            SlidingWindowRateLimiter rateLimiter,
            SourceUrlValidator sourceUrlValidator,
            AdminAuditLogService auditLogService,
            OpsCommandPublisher opsCommandPublisher,
            ObjectMapper objectMapper,
            HttpClient httpClient,
            ComplianceLexiconService complianceLexiconService
    ) {
        this.mongoTemplate = mongoTemplate;
        this.channelRepository = channelRepository;
        this.redisTemplate = redisTemplate;
        this.rateLimiter = rateLimiter;
        this.sourceUrlValidator = sourceUrlValidator;
        this.auditLogService = auditLogService;
        this.opsCommandPublisher = opsCommandPublisher;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.complianceLexiconService = complianceLexiconService;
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
                .map(AdminSourceChannelService::toSourceItem)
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

    public AdminOpsCommandPayload resetSourceCircuit(String sourceId, AuthenticatedUser actor, String actorIp) {
        String operatorId = (actor != null && actor.userId() != null) ? actor.userId() : "admin";
        AdminOpsCommandPayload result = resetSourceCircuit(sourceId, operatorId);
        recordAudit(
                actor,
                actorIp,
                "source.reset_circuit",
                "source",
                result.sourceId(),
                null,
                Map.of("command_id", result.commandId(), "accepted", result.accepted())
        );
        return result;
    }

    public AdminOpsCommandPayload resetSourceCircuit(String sourceId, String operatorId) {
        String normalizedSourceId = requireNonBlank(sourceId, "source_id");
        if (opsCommandPublisher == null) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "ops command publisher is not configured");
        }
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

    public AdminSourceItem createSource(AdminSourceCreateRequest request, AuthenticatedUser actor, String actorIp) {
        String sourceId = request.sourceId().trim();
        String name = requireNonBlank(request.name(), "name");
        assertTextAllowed(name, "信源名称");
        String region = validateEnum(request.region(), VALID_REGIONS, "region");
        String connectorType = validateEnum(request.connectorType(), VALID_CONNECTOR_TYPES, "connector_type");
        URI validatedUri = sourceUrlValidator.validate(request.baseUrl());
        String channelKey = requireNonBlank(request.defaultChannelKey(), "default_channel_key");
        int maxItems = validateRange(request.maxItemsPerRun(), 1, 50, "max_items_per_run");
        boolean useProxy = Boolean.TRUE.equals(request.useProxy());
        boolean enabled = Boolean.TRUE.equals(request.enabled());

        Document existing = mongoTemplate.findOne(
                Query.query(Criteria.where("source_id").is(sourceId)),
                Document.class,
                "sources"
        );
        if (existing != null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "source_id already exists: " + sourceId);
        }
        ensureChannelExists(channelKey);

        Document doc = new Document();
        doc.put("source_id", sourceId);
        doc.put("name", name);
        doc.put("region", region);
        doc.put("connector_type", connectorType);
        doc.put("base_url", validatedUri.toString());
        doc.put("use_proxy", useProxy);
        doc.put("default_channel_key", channelKey);
        doc.put("max_items_per_run", maxItems);
        doc.put("enabled", enabled);
        doc.put("circuit_state", "closed");
        doc.put("failure_count", 0);
        doc.put("circuit_open_until", null);
        doc.put("last_fetched_at", null);
        doc.put("last_error", null);
        doc.put("schema_version", SCHEMA_VERSION);

        mongoTemplate.insert(doc, "sources");
        AdminSourceItem created = toSourceItem(doc);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("name", name);
        after.put("region", region);
        after.put("connector_type", connectorType);
        after.put("default_channel_key", channelKey);
        after.put("use_proxy", useProxy);
        after.put("max_items_per_run", maxItems);
        after.put("enabled", enabled);
        recordAudit(actor, actorIp, "source.create", "source", sourceId, null, after);
        return created;
    }

    public AdminSourceItem updateSource(
            String sourceId,
            AdminSourcePatchRequest request,
            AuthenticatedUser actor,
            String actorIp
    ) {
        String normalizedSourceId = requireNonBlank(sourceId, "source_id");
        if (request == null || isEmptySourcePatch(request)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "at least one field must be provided for source update");
        }

        Update update = new Update();
        Map<String, Object> after = new LinkedHashMap<>();
        if (request.enabled() != null) {
            update.set("enabled", request.enabled());
            after.put("enabled", request.enabled());
        }
        if (request.name() != null) {
            String trimmedName = requireNonBlank(request.name(), "name");
            assertTextAllowed(trimmedName, "信源名称");
            update.set("name", trimmedName);
            after.put("name", trimmedName);
        }
        if (request.region() != null) {
            String region = validateEnum(request.region(), VALID_REGIONS, "region");
            update.set("region", region);
            after.put("region", region);
        }
        if (request.connectorType() != null) {
            String connectorType = validateEnum(request.connectorType(), VALID_CONNECTOR_TYPES, "connector_type");
            update.set("connector_type", connectorType);
            after.put("connector_type", connectorType);
        }
        if (request.baseUrl() != null) {
            URI validatedUri = sourceUrlValidator.validate(request.baseUrl());
            update.set("base_url", validatedUri.toString());
            after.put("base_url", validatedUri.toString());
        }
        if (request.useProxy() != null) {
            update.set("use_proxy", request.useProxy());
            after.put("use_proxy", request.useProxy());
        }
        if (request.defaultChannelKey() != null) {
            String channelKey = requireNonBlank(request.defaultChannelKey(), "default_channel_key");
            ensureChannelExists(channelKey);
            update.set("default_channel_key", channelKey);
            after.put("default_channel_key", channelKey);
        }
        if (request.maxItemsPerRun() != null) {
            int maxItems = validateRange(request.maxItemsPerRun(), 1, 50, "max_items_per_run");
            update.set("max_items_per_run", maxItems);
            after.put("max_items_per_run", maxItems);
        }

        Document updated = mongoTemplate.findAndModify(
                Query.query(Criteria.where("source_id").is(normalizedSourceId)),
                update,
                FindAndModifyOptions.options().returnNew(true),
                Document.class,
                "sources"
        );
        if (updated == null) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "source not found: " + normalizedSourceId);
        }

        String action = request.isToggleOnly() ? "source.toggle" : "source.update";
        recordAudit(actor, actorIp, action, "source", normalizedSourceId, null, after);
        return toSourceItem(updated);
    }

    public AdminSourceDeletePayload deleteSource(String sourceId, AuthenticatedUser actor, String actorIp) {
        String normalizedSourceId = requireNonBlank(sourceId, "source_id");
        DeleteResult result = mongoTemplate.remove(
                Query.query(Criteria.where("source_id").is(normalizedSourceId)),
                "sources"
        );
        if (result == null || result.getDeletedCount() == 0L) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "source not found: " + normalizedSourceId);
        }
        recordAudit(actor, actorIp, "source.delete", "source", normalizedSourceId, null, Map.of("deleted", true));
        return new AdminSourceDeletePayload(normalizedSourceId, true);
    }

    public AdminSourceTestPayload testSource(String sourceId, AuthenticatedUser actor, String actorIp) {
        String normalizedSourceId = requireNonBlank(sourceId, "source_id");
        if (rateLimiter != null) {
            String subject = (actor != null && actor.userId() != null) ? actor.userId() : "admin";
            rateLimiter.checkAllowed(RateLimitPolicies.ADMIN_SOURCE_TEST, subject);
        }

        Document sourceDoc = mongoTemplate.findOne(
                Query.query(Criteria.where("source_id").is(normalizedSourceId)),
                Document.class,
                "sources"
        );
        if (sourceDoc == null) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "source not found: " + normalizedSourceId);
        }

        boolean useProxy = Boolean.TRUE.equals(sourceDoc.get("use_proxy"));
        String connectorType = sourceDoc.get("connector_type") != null
                ? String.valueOf(sourceDoc.get("connector_type"))
                : "rss";
        String baseUrl = sourceDoc.get("base_url") != null ? String.valueOf(sourceDoc.get("base_url")) : "";

        AdminSourceTestPayload result;
        if (useProxy) {
            result = new AdminSourceTestPayload(
                    normalizedSourceId,
                    true,
                    null,
                    0L,
                    null,
                    0,
                    true,
                    "该信源启用了出站代理，请通过触发单源采集验证连通性"
            );
        } else {
            URI validatedUri = sourceUrlValidator.validate(baseUrl);
            result = executeSafeGetTest(normalizedSourceId, connectorType, validatedUri);
        }

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("ok", result.ok());
        after.put("status_code", result.statusCode());
        after.put("latency_ms", result.latencyMs());
        after.put("preview_count", result.previewCount());
        after.put("proxy_skipped", result.proxySkipped());
        recordAudit(actor, actorIp, "source.test", "source", normalizedSourceId, null, after);
        return result;
    }

    public List<AdminChannelItem> listChannels() {
        List<ChannelDocument> docs = channelRepository.findAll(Sort.by(Sort.Direction.ASC, "sort_order"));
        if (docs == null || docs.isEmpty()) {
            return List.of();
        }
        return docs.stream().map(AdminSourceChannelService::toChannelItem).toList();
    }

    public AdminChannelItem createChannel(
            AdminChannelCreateRequest request,
            AuthenticatedUser actor,
            String actorIp
    ) {
        String channelKey = request.channelKey().trim();
        String displayName = requireNonBlank(request.displayName(), "display_name");
        String description = request.description() != null ? request.description().trim() : "";
        assertTextAllowed(displayName, "频道名称");
        assertTextAllowed(description, "频道描述");
        int sortOrder = validateRange(request.sortOrder(), 0, 999, "sort_order");
        boolean enabled = Boolean.TRUE.equals(request.enabled());

        AdminChannelItem.CompliancePolicyDto policy = request.compliancePolicy() != null
                ? request.compliancePolicy()
                : new AdminChannelItem.CompliancePolicyDto(true, true);
        enforceComplianceLock(channelKey, policy);

        if (channelRepository.findByChannelKey(channelKey).isPresent()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "channel_key already exists: " + channelKey);
        }

        Instant now = Instant.now();
        ChannelDocument saved = channelRepository.save(new ChannelDocument(
                null,
                channelKey,
                displayName,
                description,
                sortOrder,
                enabled,
                new ChannelDocument.CompliancePolicy(
                        policy.forbidInvestmentAdvice(),
                        policy.forbidStockRecommendation()
                ),
                SCHEMA_VERSION,
                now
        ));
        bumpPlazaCacheVersions(channelKey);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("display_name", displayName);
        after.put("sort_order", sortOrder);
        after.put("enabled", enabled);
        after.put("forbid_investment_advice", policy.forbidInvestmentAdvice());
        after.put("forbid_stock_recommendation", policy.forbidStockRecommendation());
        recordAudit(actor, actorIp, "channel.create", "channel", channelKey, null, after);
        return toChannelItem(saved);
    }

    public AdminChannelItem updateChannel(
            String channelKey,
            AdminChannelPatchRequest request,
            AuthenticatedUser actor,
            String actorIp
    ) {
        String normalizedKey = requireNonBlank(channelKey, "channel_key");
        if (request == null || isEmptyChannelPatch(request)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "at least one field must be provided for channel update");
        }

        ChannelDocument existing = channelRepository.findByChannelKey(normalizedKey)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "channel not found: " + normalizedKey));

        String nextDisplayName = request.displayName() != null
                ? requireNonBlank(request.displayName(), "display_name")
                : existing.displayName();
        String nextDescription = request.description() != null
                ? request.description().trim()
                : existing.description();
        if (request.displayName() != null) {
            assertTextAllowed(nextDisplayName, "频道名称");
        }
        if (request.description() != null) {
            assertTextAllowed(nextDescription, "频道描述");
        }
        int nextSortOrder = request.sortOrder() != null
                ? validateRange(request.sortOrder(), 0, 999, "sort_order")
                : existing.sortOrder();
        boolean nextEnabled = request.enabled() != null ? request.enabled() : existing.enabled();

        ChannelDocument.CompliancePolicy prevPolicy = existing.compliancePolicy() != null
                ? existing.compliancePolicy()
                : new ChannelDocument.CompliancePolicy(true, true);
        AdminChannelItem.CompliancePolicyDto nextPolicyDto = request.compliancePolicy() != null
                ? request.compliancePolicy()
                : new AdminChannelItem.CompliancePolicyDto(
                        prevPolicy.forbidInvestmentAdvice(),
                        prevPolicy.forbidStockRecommendation()
                );
        enforceComplianceLock(normalizedKey, nextPolicyDto);

        ChannelDocument updatedDoc = new ChannelDocument(
                existing.id(),
                existing.channelKey(),
                nextDisplayName,
                nextDescription,
                nextSortOrder,
                nextEnabled,
                new ChannelDocument.CompliancePolicy(
                        nextPolicyDto.forbidInvestmentAdvice(),
                        nextPolicyDto.forbidStockRecommendation()
                ),
                SCHEMA_VERSION,
                Instant.now()
        );
        ChannelDocument saved = channelRepository.save(updatedDoc);
        bumpPlazaCacheVersions(normalizedKey);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("display_name", saved.displayName());
        after.put("sort_order", saved.sortOrder());
        after.put("enabled", saved.enabled());
        after.put("forbid_investment_advice", nextPolicyDto.forbidInvestmentAdvice());
        after.put("forbid_stock_recommendation", nextPolicyDto.forbidStockRecommendation());
        recordAudit(actor, actorIp, "channel.update", "channel", normalizedKey, null, after);
        return toChannelItem(saved);
    }

    private AdminSourceTestPayload executeSafeGetTest(String sourceId, String connectorType, URI validatedUri) {
        long startNs = System.nanoTime();
        try {
            HttpRequest httpRequest = HttpRequest.newBuilder(validatedUri)
                    .timeout(TEST_TIMEOUT)
                    .header("User-Agent", "PulseHub-SourceTester/1.0")
                    .GET()
                    .build();
            HttpResponse<InputStream> response = httpClient.send(
                    httpRequest,
                    HttpResponse.BodyHandlers.ofInputStream()
            );
            long latencyMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            int statusCode = response.statusCode();
            String contentType = response.headers().firstValue("Content-Type").orElse(null);
            String bodySnippet = readCappedUtf8(response.body(), MAX_RESPONSE_BYTES);
            boolean ok = statusCode >= 200 && statusCode < 300;
            int previewCount = ok ? estimatePreviewCount(connectorType, bodySnippet) : 0;
            String detail = ok
                    ? "连通正常，预计识别 " + previewCount + " 条内容"
                    : "目标站点返回非 2xx 状态（HTTP " + statusCode + "）";
            return new AdminSourceTestPayload(
                    sourceId,
                    ok,
                    statusCode,
                    latencyMs,
                    contentType,
                    previewCount,
                    false,
                    detail
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            long latencyMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            return new AdminSourceTestPayload(sourceId, false, null, latencyMs, null, 0, false, "连通测试被中断");
        } catch (Exception ex) {
            long latencyMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            log.warn("Source connectivity test failed source_id={}: {}", sourceId, ex.getMessage());
            return new AdminSourceTestPayload(
                    sourceId,
                    false,
                    null,
                    latencyMs,
                    null,
                    0,
                    false,
                    "连接超时或目标站点不可达"
            );
        }
    }

    private int estimatePreviewCount(String connectorType, String body) {
        if (body == null || body.isBlank()) {
            return 0;
        }
        String type = connectorType == null ? "rss" : connectorType.trim().toLowerCase(Locale.ROOT);
        if ("eastmoney_json".equals(type)) {
            return estimateJsonItems(body);
        }
        if ("qstheory_html".equals(type)) {
            return countMatches(QS_LINK_PATTERN, body);
        }
        if ("xinhua_html".equals(type)) {
            return countMatches(XINHUA_LINK_PATTERN, body);
        }
        return countMatches(RSS_ITEM_PATTERN, body);
    }

    private int estimateJsonItems(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            if (root.isArray()) {
                return root.size();
            }
            for (String candidate : List.of("items", "list", "data", "records")) {
                JsonNode node = root.path(candidate);
                if (node.isArray()) {
                    return node.size();
                }
                if (node.isObject()) {
                    for (String nested : List.of("list", "items", "records", "news")) {
                        JsonNode inner = node.path(nested);
                        if (inner.isArray()) {
                            return inner.size();
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            return 0;
        }
        return 0;
    }

    private static int countMatches(Pattern pattern, String input) {
        Matcher matcher = pattern.matcher(input);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static String readCappedUtf8(InputStream stream, int maxBytes) throws IOException {
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int remaining = maxBytes;
            int read;
            while (remaining > 0 && (read = in.read(buffer, 0, Math.min(buffer.length, remaining))) != -1) {
                out.write(buffer, 0, read);
                remaining -= read;
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    private void ensureChannelExists(String channelKey) {
        if (channelRepository.findByChannelKey(channelKey).isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "default_channel_key not found: " + channelKey);
        }
    }

    private static void enforceComplianceLock(String channelKey, AdminChannelItem.CompliancePolicyDto policy) {
        if (LOCKED_COMPLIANCE_CHANNEL.equals(channelKey)
                && (!policy.forbidInvestmentAdvice() || !policy.forbidStockRecommendation())) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "business_industry channel requires forbid_investment_advice=true and forbid_stock_recommendation=true"
            );
        }
    }

    private void bumpPlazaCacheVersions(String channelKey) {
        EventCacheVersionService.bumpPlazaSafe(redisTemplate, channelKey);
    }

    private void recordAudit(
            AuthenticatedUser actor,
            String actorIp,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> before,
            Map<String, Object> after
    ) {
        if (auditLogService == null) {
            return;
        }
        auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                actor,
                actorIp,
                action,
                targetType,
                targetId,
                null,
                before,
                after
        ));
    }

    static AdminSourceItem toSourceItem(Document doc) {
        return new AdminSourceItem(
                BsonDocumentUtils.asString(doc.get("source_id"), ""),
                BsonDocumentUtils.asString(doc.get("name"), ""),
                BsonDocumentUtils.asString(doc.get("region"), "domestic"),
                BsonDocumentUtils.asString(doc.get("connector_type"), "rss"),
                BsonDocumentUtils.asString(doc.get("default_channel_key"), ""),
                Boolean.TRUE.equals(doc.get("use_proxy")),
                BsonDocumentUtils.toInt(doc.get("max_items_per_run"), 0),
                Boolean.TRUE.equals(doc.get("enabled")),
                BsonDocumentUtils.asString(doc.get("circuit_state"), "closed"),
                BsonDocumentUtils.toInt(doc.get("failure_count"), 0),
                BsonDocumentUtils.toInstant(doc.get("circuit_open_until")),
                BsonDocumentUtils.toInstant(doc.get("last_fetched_at")),
                BsonDocumentUtils.asString(doc.get("last_error"), null),
                BsonDocumentUtils.asString(doc.get("base_url"), null)
        );
    }

    private static AdminChannelItem toChannelItem(ChannelDocument doc) {
        ChannelDocument.CompliancePolicy policy = doc.compliancePolicy() != null
                ? doc.compliancePolicy()
                : new ChannelDocument.CompliancePolicy(true, true);
        return new AdminChannelItem(
                doc.channelKey(),
                doc.displayName(),
                doc.description() != null ? doc.description() : "",
                doc.sortOrder(),
                doc.enabled(),
                new AdminChannelItem.CompliancePolicyDto(
                        policy.forbidInvestmentAdvice(),
                        policy.forbidStockRecommendation()
                ),
                doc.updatedAt()
        );
    }

    private static boolean isEmptySourcePatch(AdminSourcePatchRequest req) {
        return req.enabled() == null
                && req.name() == null
                && req.region() == null
                && req.connectorType() == null
                && req.baseUrl() == null
                && req.useProxy() == null
                && req.defaultChannelKey() == null
                && req.maxItemsPerRun() == null;
    }

    private static boolean isEmptyChannelPatch(AdminChannelPatchRequest req) {
        return req.displayName() == null
                && req.description() == null
                && req.sortOrder() == null
                && req.enabled() == null
                && req.compliancePolicy() == null;
    }

    private static String validateEnum(String raw, Set<String> allowed, String field) {
        String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid " + field + ": " + raw);
        }
        return normalized;
    }

    private static int validateRange(int value, int min, int max, String field) {
        if (value < min || value > max) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, field + " must be between " + min + " and " + max);
        }
        return value;
    }

    private void assertTextAllowed(String text, String fieldLabel) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (complianceLexiconService != null) {
            complianceLexiconService.assertTextAllowed(text, fieldLabel);
        } else if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(text)) {
            throw new PulseHubException(
                    ErrorCode.CONTENT_MODERATION_BLOCKED,
                    "输入内容「" + fieldLabel + "」包含受限或违规词汇，请修改后重试"
            );
        }
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, field + " must not be blank");
        }
        return value.trim();
    }
}
