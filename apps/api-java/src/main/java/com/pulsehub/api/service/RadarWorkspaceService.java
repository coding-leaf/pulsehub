package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.RadarActivityPointDto;
import com.pulsehub.api.api.dto.RadarDigestDeliverResponse;
import com.pulsehub.api.api.dto.RadarDigestKeyChangeDto;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RadarFeedItemDto;
import com.pulsehub.api.api.dto.RadarOriginEventDto;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarTrackFromEventResponse;
import com.pulsehub.api.api.dto.RadarWorkspaceResponse;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.RadarSyncPayload;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.notification.WebhookClient;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.SecretBox;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bson.Document;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Manages event-anchored tracking radars, workspace feeds, unread watermarks,
 * and cached/on-demand AI stage digests.
 */
@Service
public class RadarWorkspaceService {

    private static final String CHANNEL_IN_APP = "in_app";
    private static final double DEFAULT_MIN_SCORE = 0.62;
    private static final int MAX_RADAR_NAME_LEN = 60;
    private static final int MAX_SEMANTIC_QUERY_LEN = 300;
    private static final int MAX_KEYWORDS = 8;
    private static final int MAX_KEYWORD_LEN = 32;
    private static final int MAX_CJK_PHRASE_LEN = 12;
    private static final int MAX_WORKSPACE_LIMIT = 50;
    private static final int MAX_DIGEST_EVENTS = 12;
    private static final int ACTIVITY_DAYS = 7;

    private static final Pattern TRAILING_DANGLING_PUNCT = Pattern.compile(
            "[\\s,，、:：;；\\-—–·/(\\[（【《“‘\"'~～+]+$"
    );
    private static final Pattern TRAILING_DANGLING_DECIMAL_DOT = Pattern.compile("(?<=\\d)\\.$");
    private static final Pattern CONTAINS_LETTER_OR_CJK = Pattern.compile("[A-Za-z\\u4e00-\\u9fff]");
    private static final Pattern PURE_NUMERIC_OR_DATE_TOKEN = Pattern.compile(
            "^(?:[+-]?\\d+(?:[.,/:-]\\d+)*(?:[%％]|[年月日季周天时分秒个元亿万千百倍家款台辆架次]+)?)+$"
    );
    private static final Pattern DATE_FRAGMENT_TOKEN = Pattern.compile(
            "^[年月日][\\u4e00-\\u9fff]{1,4}(?:[A-Za-z0-9.+-]{1,12})?$"
    );
    private static final Pattern NUMERIC_DATE_STRIP_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_-])\\d+(?:[.,/:-]\\d+)*(?:[%％]|[年月日季周天时分秒万亿千百个家款台辆架次倍元美元欧元港元日元]+|(?![A-Za-z]))"
    );
    private static final Pattern CLAUSE_SPLIT_PATTERN = Pattern.compile(
            "[\\s,，。、;；:：!！?？()（）\\[\\]【】《》<>“”\"'‘’—–·|/\\\\]+"
                    + "|同比增长|同比下降|同比上涨|同比下跌|同比升至|同比降至|同比反弹"
                    + "|环比增长|环比下降|环比升至|环比降至"
                    + "|同比|环比|反弹至|攀升至|回落至|回升至|飙升至|暴跌至|跌至|升至|降至|涨至|增至|减至"
                    + "|创下|创出|创新高|创新低|创纪录|创历史|突破|超过|超出|达到|引发|导致|推动|带动|加速|放缓"
                    + "|维持|保持|不变|预计|预测|宣布|发布|公布|披露|显示|表明|指出|表示|回应|强调|认为|呼吁|警告|暗示|释放"
                    + "|新增|开售|上架|推出|上线|开启|启动|正式|全面|持续|进一步|以来|新高|新低|前值|增速"
                    + "|目前|最新|近期|日前|今日|昨日|今年|去年|明年|正在|已经|再次|继续|后续|年内|同步"
                    + "|以及|或者|同时|并且|此外|因此|其中|关于|对于|针对|通过|根据|按照"
                    + "|成为|作为|获得|实现|完成|提升|增加|减少|下降|上升|上涨|下跌|走高|走低|反弹|回落"
                    + "|搭载|接入|配备|采用|支持|重新评估|重新|评估|关注|影响|面临|迎来|压力|预期|路径|走势|水平|风险"
                    + "|方面|相关|部分|多个|多项|一批|首款|全新|不断|依然|仍然|大幅|小幅|微幅|显著|明显|整体|再添|变数"
                    + "|(?<![共平中太协调亲温融])和(?![平谐解气尚])|[的了与被把]"
    );
    private static final Pattern ATOMIC_PHRASE_LOOKAHEAD_SPLIT = Pattern.compile(
            "(?<=^[\\u4e00-\\u9fff]{2,8})(?=物价指数|价格指数|货币政策|财政政策|利率政策|降息|加息|监管机构)"
    );
    private static final Pattern LEADING_PARTICLE_PATTERN = Pattern.compile(
            "^(?:(?:市场|机构|外界|投资者|分析师|业界|官方|监管)对|对(?![外话冲比抗称等应])|[向从在受据因就拟将并或及])"
    );
    private static final Pattern TRAILING_PARTICLE_PATTERN = Pattern.compile(
            "[称等的了着过与及并对向从在]+$"
    );
    private static final Pattern ASCII_ENTITY_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9])(?:[A-Za-z][A-Za-z0-9]*(?:[-+][A-Za-z0-9]+)*|\\d+[A-Za-z][A-Za-z0-9]*)(?![A-Za-z0-9])"
    );
    private static final Pattern CJK_PREFIX_ASCII_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9\\u4e00-\\u9fff])([\\u4e00-\\u9fff]{1,4})([A-Za-z][A-Za-z0-9+-]{1,12})(?![A-Za-z0-9])"
    );
    private static final Pattern ASCII_CJK_SUFFIX_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9])([A-Za-z][A-Za-z0-9+-]{1,12})([\\u4e00-\\u9fff]{1,4})(?![\\u4e00-\\u9fff])"
    );
    private static final Pattern PURE_CJK_PATTERN = Pattern.compile("^[\\u4e00-\\u9fff]+$");
    private static final Pattern CJK_SEGMENT_PATTERN = Pattern.compile("[\\u4e00-\\u9fff]{2,12}");

    private static final Set<String> GENERIC_METRIC_LABELS = Set.of(
            "数据发布时点", "发布时间", "发布时点", "统计周期", "统计时间", "统计口径",
            "数据来源", "信息来源", "时间", "日期", "时点", "周期", "来源", "主体",
            "合作主体", "施压主体", "监管主体", "涉事主体", "核心人物", "关键人物", "相关人物",
            "屏蔽时长", "持续时长", "谈判核心议题", "核心议题", "市值增量", "天地通话次数",
            "同比前值", "环比前值", "前值", "预期值", "当前值", "最新值", "数值", "指标", "数据指标"
    );

    private static final Set<String> STOP_TOKENS = Set.of(
            "的", "了", "和", "与", "及", "在", "对", "将", "向", "从", "为", "被", "把",
            "关于", "对于", "通过", "根据", "以及", "同时", "并且", "此外", "因此", "其中",
            "美国", "中国", "日本", "韩国", "欧洲", "英国", "德国", "法国",
            "全球", "国际", "国内", "我国", "海外", "多国", "世界", "全国",
            "市场", "公司", "企业", "行业", "政府", "部门", "机构", "平台",
            "产品", "系统", "服务", "技术", "项目", "业务", "领域", "方面", "部分",
            "整体", "核心", "重要", "主要", "相关", "其他", "多个", "多项",
            "发展", "增长", "下降", "上涨", "下跌", "同比", "环比", "新高", "新低",
            "反弹", "回落", "升至", "降至", "发布", "宣布", "公布", "显示", "表示", "回应",
            "新增", "开售", "上架", "推出", "正式", "持续", "推进", "推动", "提升", "提高",
            "降低", "增加", "减少", "加强", "加快", "全面", "进一步", "预计", "预测",
            "最新", "近期", "今日", "昨日", "日前", "今年", "去年", "明年", "目前", "当前", "未来", "以来",
            "消息", "报道", "新闻", "数据", "报告", "公告", "声明", "通知", "文件", "计划", "方案"
    );

    private static final Set<String> ENGLISH_STOP_TOKENS = Set.of(
            "the", "and", "for", "with", "from", "that", "this", "are", "was", "were",
            "has", "have", "had", "will", "would", "can", "could", "may", "might",
            "its", "not", "but", "new", "via", "vs", "inc", "corp", "ltd", "llc",
            "com", "org", "net", "http", "https", "www", "news", "report", "data",
            "market", "company", "global", "china", "usa", "us", "uk"
    );

    private final RadarRuleRepository radarRuleRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final NotificationChannelRepository channelRepository;
    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final RadarSyncPublisher radarSyncPublisher;
    private final AiRpcClient aiRpcClient;
    private final SecretBox secretBox;
    private final MailSender mailSender;
    private final WebhookClient webhookClient;
    private final PulseHubProperties properties;
    private final ObjectMapper objectMapper;

    public RadarWorkspaceService(
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            AiRpcClient aiRpcClient,
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient,
            PulseHubProperties properties,
            ObjectMapper objectMapper
    ) {
        this.radarRuleRepository = radarRuleRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.channelRepository = channelRepository;
        this.userRepository = userRepository;
        this.mongoTemplate = mongoTemplate;
        this.quotaService = quotaService;
        this.rateLimiter = rateLimiter;
        this.radarSyncPublisher = radarSyncPublisher;
        this.aiRpcClient = aiRpcClient;
        this.secretBox = secretBox;
        this.mailSender = mailSender;
        this.webhookClient = webhookClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public List<RadarResponse> listRadars(String userId) {
        List<RadarRuleDocument> radars = radarRuleRepository.findByUserIdOrderByCreatedAtDesc(userId);
        if (radars.isEmpty()) {
            return List.of();
        }

        Map<String, RadarRuleDocument> radarById = radars.stream()
                .collect(Collectors.toMap(RadarRuleDocument::radarId, Function.identity(), (a, b) -> a));

        // Single partial projection to org.bson.Document (avoids N+1 queries and primitive record pitfalls).
        Query logsQuery = Query.query(Criteria.where("user_id").is(userId)
                .and("channel_type").is(CHANNEL_IN_APP));
        logsQuery.fields().include("radar_id").include("created_at").include("read_at");
        List<Document> logDocs = mongoTemplate.find(logsQuery, Document.class, "delivery_logs");

        Map<String, int[]> countsByRadarId = new HashMap<>();
        for (Document doc : logDocs) {
            String radarId = doc.getString("radar_id");
            RadarRuleDocument radar = radarId != null ? radarById.get(radarId) : null;
            if (radar == null) {
                continue;
            }
            int[] counters = countsByRadarId.computeIfAbsent(radarId, k -> new int[2]);
            counters[0]++;
            if (isUnreadLog(doc, radar.lastViewedAt())) {
                counters[1]++;
            }
        }

        return radars.stream()
                .map(radar -> {
                    int[] counters = countsByRadarId.getOrDefault(radar.radarId(), new int[2]);
                    return RadarService.toResponse(radar, counters[1], counters[0]);
                })
                .toList();
    }

    public RadarTrackFromEventResponse trackFromEvent(AuthenticatedUser user, String eventId) {
        EventDocument event = requirePassedEvent(eventId);

        // Idempotency check BEFORE rate limit or radar count quota check.
        Optional<RadarRuleDocument> existingOpt = radarRuleRepository
                .findByUserIdAndOriginClusterId(user.userId(), event.eventId());
        if (existingOpt.isPresent()) {
            RadarRuleDocument existing = existingOpt.get();
            RadarStats stats = computeSingleRadarStats(user.userId(), existing);
            return new RadarTrackFromEventResponse(
                    RadarService.toResponse(existing, stats.unreadCount(), stats.totalMatchedCount()),
                    true
            );
        }

        rateLimiter.checkAllowed(RateLimitPolicies.RADAR_CREATE, user.userId());
        long currentCount = radarRuleRepository.countByUserId(user.userId());
        int radarLimit = quotaService.getRadarLimit(user.planTier());
        if (currentCount >= radarLimit) {
            throw new PulseHubException(
                    ErrorCode.QUOTA_EXCEEDED,
                    "radar limit reached (" + radarLimit + ")"
            );
        }

        Instant now = Instant.now();
        String radarId = "rad_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String name = deriveRadarName(event.title());
        String semanticQuery = deriveSemanticQuery(event.title(), event.summaryLead());
        List<String> keywords = deriveKeywords(event);

        RadarRuleDocument created = new RadarRuleDocument(
                null,
                radarId,
                user.userId(),
                user.userId(),
                name,
                keywords,
                List.of(),
                semanticQuery,
                List.of(),
                null,
                DEFAULT_MIN_SCORE,
                true,
                event.eventId(),
                null,
                now,
                null,
                now,
                now,
                "0.5"
        );
        RadarRuleDocument saved = radarRuleRepository.save(created);
        insertAnchorDeliveryLog(user.userId(), saved, event, now);
        publishRadarUpserted(saved);

        return new RadarTrackFromEventResponse(RadarService.toResponse(saved, 1, 1), false);
    }

    public RadarWorkspaceResponse getWorkspace(AuthenticatedUser user, String radarId, int limit) {
        RadarRuleDocument radar = requireOwnedRadar(user.userId(), radarId);
        int effectiveLimit = Math.max(1, Math.min(limit, MAX_WORKSPACE_LIMIT));

        Query feedQuery = Query.query(Criteria.where("user_id").is(user.userId())
                        .and("radar_id").is(radarId)
                        .and("channel_type").is(CHANNEL_IN_APP))
                .with(Sort.by(Sort.Order.desc("created_at")))
                .limit(effectiveLimit);
        List<DeliveryLogDocument> logs = mongoTemplate.find(feedQuery, DeliveryLogDocument.class);

        Set<String> candidateEventIds = logs.stream()
                .map(DeliveryLogDocument::eventId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Map<String, EventDocument> passedEventsById = candidateEventIds.isEmpty()
                ? Map.of()
                : eventRepository.findByEventIdInAndSafetyStatus(candidateEventIds, SafetyStatus.PASSED.getValue())
                        .stream()
                        .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                        .collect(Collectors.toMap(EventDocument::eventId, Function.identity(), (a, b) -> a));

        List<RadarFeedItemDto> items = new ArrayList<>();
        Set<String> seenEventIds = new HashSet<>();
        for (DeliveryLogDocument log : logs) {
            EventDocument event = passedEventsById.get(log.eventId());
            if (event == null || !seenEventIds.add(event.eventId())) {
                continue;
            }
            Instant matchedAt = log.createdAt();
            boolean isNew = radar.lastViewedAt() == null
                    || (matchedAt != null && matchedAt.isAfter(radar.lastViewedAt()));
            items.add(new RadarFeedItemDto(
                    log.deliveryId(),
                    event.eventId(),
                    event.title(),
                    event.summaryLead(),
                    event.coverImageUrl(),
                    event.channelKey(),
                    event.sourceNames() != null ? event.sourceNames() : List.of(),
                    event.articleCount(),
                    event.distinctSources(),
                    event.heatScore(),
                    log.matchScore(),
                    log.matchedTerms() != null ? log.matchedTerms() : List.of(),
                    isNew,
                    matchedAt,
                    event.publishedAt()
            ));
        }

        RadarStats stats = computeSingleRadarStats(user.userId(), radar);
        RadarOriginEventDto originEvent = resolveOriginEvent(radar.originClusterId(), passedEventsById);
        RadarDigestResponse latestDigest = radar.latestDigest() != null
                ? toDigestResponse(radar.latestDigest(), false)
                : null;
        RadarResponse radarDto = RadarService.toResponse(radar, stats.unreadCount(), stats.totalMatchedCount());

        return new RadarWorkspaceResponse(
                radarDto,
                originEvent,
                latestDigest,
                stats.unreadCount(),
                stats.totalMatchedCount(),
                stats.activity7d(),
                items
        );
    }

    public void markViewed(AuthenticatedUser user, String radarId) {
        requireOwnedRadar(user.userId(), radarId);
        Instant now = Instant.now();

        mongoTemplate.updateFirst(
                Query.query(Criteria.where("radar_id").is(radarId).and("user_id").is(user.userId())),
                new Update().set("last_viewed_at", now).set("updated_at", now),
                RadarRuleDocument.class
        );
        mongoTemplate.updateMulti(
                Query.query(Criteria.where("user_id").is(user.userId())
                        .and("radar_id").is(radarId)
                        .and("channel_type").is(CHANNEL_IN_APP)
                        .and("read_at").is(null)),
                new Update().set("read_at", now),
                DeliveryLogDocument.class
        );
    }

    public RadarDigestResponse generateDigest(AuthenticatedUser user, String radarId, boolean force) {
        RadarRuleDocument radar = requireOwnedRadar(user.userId(), radarId);
        List<String> passedEventIds = resolvePassedRadarEventIds(user.userId(), radar, MAX_DIGEST_EVENTS);
        if (passedEventIds.isEmpty()) {
            throw new PulseHubException(
                    ErrorCode.NO_PASSED_EVENTS,
                    "这个追踪主题暂时还没有匹配到新动态，待有新进展后再来生成主题简报"
            );
        }

        // Cache check BEFORE rate limit & quota deduction.
        RadarRuleDocument.RadarDigestSnapshot latest = radar.latestDigest();
        if (!force && latest != null && latest.sourceEventIds() != null
                && new HashSet<>(latest.sourceEventIds()).containsAll(passedEventIds)) {
            return toDigestResponse(latest, true);
        }

        rateLimiter.checkAllowed(RateLimitPolicies.RADAR_DIGEST, user.userId());
        quotaService.consume(user.userId(), user.planTier(), QuotaMetric.RADAR_DIGESTS);

        return aiRpcClient.requestRadarDigest(new AiRpcClient.RadarDigestRpcRequest(
                user.userId(),
                radar.radarId(),
                radar.name(),
                radar.semanticQuery() != null ? radar.semanticQuery() : "",
                passedEventIds,
                force,
                null
        ));
    }

    public RadarDigestDeliverResponse deliverDigestForUser(AuthenticatedUser user, String radarId) {
        RadarRuleDocument radar = requireOwnedRadar(user.userId(), radarId);
        rateLimiter.checkAllowed(RateLimitPolicies.RADAR_DIGEST, user.userId());
        return deliverDigestToChannels(radar, true);
    }

    public RadarDigestDeliverResponse deliverDigestToChannels(RadarRuleDocument radar, boolean forceGenerate) {
        List<String> passedEventIds = resolvePassedRadarEventIds(radar.userId(), radar, MAX_DIGEST_EVENTS);
        if (passedEventIds.isEmpty()) {
            if (!forceGenerate) {
                return new RadarDigestDeliverResponse(0, 0, null);
            }
            throw new PulseHubException(
                    ErrorCode.NO_PASSED_EVENTS,
                    "这个追踪主题暂时还没有匹配到新动态，待有新进展后再来推送主题简报"
            );
        }

        UserDocument owner = userRepository.findByUserId(radar.userId()).orElse(null);
        if (owner == null || !"active".equals(owner.status())) {
            if (!forceGenerate) {
                return new RadarDigestDeliverResponse(0, 0, null);
            }
            throw new PulseHubException(ErrorCode.FORBIDDEN, "account is inactive");
        }
        String planTier = owner.planTier() != null ? owner.planTier() : "free";

        RadarRuleDocument.RadarDigestSnapshot latest = radar.latestDigest();
        RadarDigestResponse digest;
        if (!forceGenerate && latest != null && latest.sourceEventIds() != null
                && new HashSet<>(latest.sourceEventIds()).containsAll(passedEventIds)) {
            digest = toDigestResponse(latest, true);
        } else {
            quotaService.consume(radar.userId(), planTier, QuotaMetric.RADAR_DIGESTS);
            digest = aiRpcClient.requestRadarDigest(new AiRpcClient.RadarDigestRpcRequest(
                    radar.userId(),
                    radar.radarId(),
                    radar.name(),
                    radar.semanticQuery() != null ? radar.semanticQuery() : "",
                    passedEventIds,
                    forceGenerate,
                    null
            ));
        }

        List<NotificationChannelDocument> externalChannels = channelRepository
                .findByUserIdAndEnabledTrueOrderByCreatedAtAsc(radar.userId())
                .stream()
                .filter(c -> !CHANNEL_IN_APP.equals(c.channelType()))
                .toList();

        if (externalChannels.isEmpty()) {
            return new RadarDigestDeliverResponse(0, 0, digest);
        }

        String today = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
        String messageText = formatDigestMessage(radar, digest);
        String primaryEventId = (digest.sourceEventIds() != null && !digest.sourceEventIds().isEmpty())
                ? digest.sourceEventIds().get(0)
                : radar.originClusterId();
        String cleanSummary = EditorialTextUtils.stripInlineCitations(digest.summary());

        int deliveredCount = 0;
        int skippedCount = 0;

        for (NotificationChannelDocument channel : externalChannels) {
            String idempotencyKey = forceGenerate
                    ? "digest_manual:" + radar.radarId() + ":"
                            + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                            + ":" + channel.channelType() + ":" + channel.channelConfigId()
                    : "digest:" + radar.radarId() + ":" + today
                            + ":" + channel.channelType() + ":" + channel.channelConfigId();

            if (!forceGenerate && deliveryLogRepository.existsByIdempotencyKey(idempotencyKey)) {
                skippedCount++;
                continue;
            }

            try {
                quotaService.consume(radar.userId(), planTier, QuotaMetric.WEBHOOK_PUSHES);
            } catch (PulseHubException ex) {
                if (ex.getErrorCode() == ErrorCode.QUOTA_EXCEEDED) {
                    saveDigestDeliveryLog(idempotencyKey, radar, primaryEventId, cleanSummary,
                            channel, "skipped", 0, "webhook_pushes quota exceeded", null);
                    skippedCount++;
                    continue;
                }
                throw ex;
            }

            String rawTarget = secretBox.decrypt(channel.targetEncrypted());
            if (rawTarget == null || rawTarget.isBlank()) {
                saveDigestDeliveryLog(idempotencyKey, radar, primaryEventId, cleanSummary,
                        channel, "failed", 1, "missing encrypted target", null);
                skippedCount++;
                continue;
            }

            boolean delivered;
            String errorMessage = null;
            if ("email".equals(channel.channelType())) {
                MailSender.MailSendResult res = mailSender.send(new MailSender.MailMessage(
                        rawTarget,
                        "【PulseHub 每日追踪简报】" + radar.name(),
                        messageText
                ));
                delivered = res.delivered();
                if (!delivered) {
                    errorMessage = res.detail();
                }
            } else {
                WebhookClient.WebhookSendResult res = webhookClient.sendText(
                        new WebhookClient.WebhookSendCommand(channel.channelType(), rawTarget, messageText)
                );
                delivered = res.delivered();
                if (!delivered) {
                    errorMessage = res.message();
                }
            }

            saveDigestDeliveryLog(
                    idempotencyKey,
                    radar,
                    primaryEventId,
                    cleanSummary,
                    channel,
                    delivered ? "sent" : "failed",
                    1,
                    errorMessage,
                    delivered ? Instant.now() : null
            );
            if (delivered) {
                deliveredCount++;
            } else {
                skippedCount++;
            }
        }

        return new RadarDigestDeliverResponse(deliveredCount, skippedCount, digest);
    }

    private void saveDigestDeliveryLog(
            String idempotencyKey,
            RadarRuleDocument radar,
            String primaryEventId,
            String cleanSummary,
            NotificationChannelDocument channel,
            String status,
            int attemptCount,
            String errorMessage,
            Instant sentAt
    ) {
        try {
            deliveryLogRepository.save(new DeliveryLogDocument(
                    null,
                    "dlv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                    idempotencyKey,
                    radar.userId(),
                    radar.radarId(),
                    radar.name(),
                    primaryEventId,
                    "【每日追踪简报】" + radar.name(),
                    cleanSummary,
                    "digest",
                    channel.channelType(),
                    channel.channelConfigId(),
                    1.0,
                    List.of(),
                    status,
                    null,
                    attemptCount,
                    errorMessage,
                    sentAt,
                    Instant.now(),
                    "0.8"
            ));
        } catch (DuplicateKeyException ignored) {
            // Concurrent duplicate already recorded
        }
    }

    private String formatDigestMessage(RadarRuleDocument radar, RadarDigestResponse digest) {
        StringBuilder sb = new StringBuilder();
        sb.append("【PulseHub 脉络智汇 · 每日追踪简报】\n");
        sb.append("追踪主题：").append(radar.name()).append("\n");
        String cleanSummary = EditorialTextUtils.stripInlineCitations(digest.summary());
        if (cleanSummary != null && !cleanSummary.isBlank()) {
            sb.append("简报摘要：").append(cleanSummary).append("\n");
        }
        if (digest.keyChanges() != null && !digest.keyChanges().isEmpty()) {
            sb.append("关键变化：\n");
            int count = 0;
            for (RadarDigestKeyChangeDto change : digest.keyChanges()) {
                if (count >= 5) {
                    break;
                }
                String cleanFact = EditorialTextUtils.stripInlineCitations(change.fact());
                if (cleanFact != null && !cleanFact.isBlank()) {
                    count++;
                    sb.append(count).append(". ").append(cleanFact).append("\n");
                }
            }
        }
        sb.append("查看工作台：").append(properties.webBaseUrl()).append("/radars");
        return sb.toString();
    }

    public List<String> resolvePassedRadarEventIds(String userId, RadarRuleDocument radar, int maxEvents) {
        Query logQuery = Query.query(Criteria.where("user_id").is(userId)
                        .and("radar_id").is(radar.radarId())
                        .and("channel_type").is(CHANNEL_IN_APP))
                .with(Sort.by(Sort.Order.desc("created_at")))
                .limit(Math.max(maxEvents * 2, 30));
        logQuery.fields().include("event_id");

        List<Document> logDocs = mongoTemplate.find(logQuery, Document.class, "delivery_logs");
        LinkedHashSet<String> orderedCandidateIds = new LinkedHashSet<>();
        for (Document doc : logDocs) {
            String eventId = doc.getString("event_id");
            if (eventId != null && !eventId.isBlank()) {
                orderedCandidateIds.add(eventId);
            }
        }
        if (radar.originClusterId() != null && !radar.originClusterId().isBlank()) {
            orderedCandidateIds.add(radar.originClusterId());
        }
        if (orderedCandidateIds.isEmpty()) {
            return List.of();
        }

        Set<String> passedSet = eventRepository
                .findByEventIdInAndSafetyStatus(orderedCandidateIds, SafetyStatus.PASSED.getValue())
                .stream()
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .map(EventDocument::eventId)
                .collect(Collectors.toSet());

        return orderedCandidateIds.stream()
                .filter(passedSet::contains)
                .limit(maxEvents)
                .toList();
    }

    private RadarRuleDocument requireOwnedRadar(String userId, String radarId) {
        return radarRuleRepository.findByRadarIdAndUserId(radarId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "radar not found"));
    }

    private EventDocument requirePassedEvent(String eventId) {
        return eventRepository.findByEventIdAndSafetyStatus(eventId, SafetyStatus.PASSED.getValue())
                .filter(event -> SafetyStatus.isPassed(event.safetyStatus()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.EVENT_NOT_FOUND));
    }

    private RadarOriginEventDto resolveOriginEvent(
            String originClusterId,
            Map<String, EventDocument> cachedPassedEvents
    ) {
        if (originClusterId == null || originClusterId.isBlank()) {
            return null;
        }
        EventDocument origin = cachedPassedEvents.get(originClusterId);
        if (origin == null) {
            origin = eventRepository.findByEventIdAndSafetyStatus(originClusterId, SafetyStatus.PASSED.getValue())
                    .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                    .orElse(null);
        }
        if (origin == null || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(origin.title(), origin.summaryLead())) {
            return null;
        }
        return new RadarOriginEventDto(
                origin.eventId(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(origin.title()),
                origin.channelKey()
        );
    }

    private RadarStats computeSingleRadarStats(String userId, RadarRuleDocument radar) {
        Query statsQuery = Query.query(Criteria.where("user_id").is(userId)
                .and("radar_id").is(radar.radarId())
                .and("channel_type").is(CHANNEL_IN_APP));
        statsQuery.fields().include("created_at").include("read_at");
        List<Document> docs = mongoTemplate.find(statsQuery, Document.class, "delivery_logs");

        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate startDate = today.minusDays(ACTIVITY_DAYS - 1L);
        Map<LocalDate, Integer> dailyCounts = new LinkedHashMap<>();
        for (int i = 0; i < ACTIVITY_DAYS; i++) {
            dailyCounts.put(startDate.plusDays(i), 0);
        }

        int total = 0;
        int unread = 0;
        for (Document doc : docs) {
            total++;
            if (isUnreadLog(doc, radar.lastViewedAt())) {
                unread++;
            }
            Instant createdAt = readInstant(doc.get("created_at"));
            if (createdAt != null) {
                LocalDate day = createdAt.atZone(ZoneOffset.UTC).toLocalDate();
                if (dailyCounts.containsKey(day)) {
                    dailyCounts.put(day, dailyCounts.get(day) + 1);
                }
            }
        }

        List<RadarActivityPointDto> activity7d = dailyCounts.entrySet().stream()
                .map(entry -> new RadarActivityPointDto(entry.getKey().toString(), entry.getValue()))
                .toList();
        return new RadarStats(unread, total, activity7d);
    }

    private void insertAnchorDeliveryLog(
            String userId,
            RadarRuleDocument radar,
            EventDocument event,
            Instant now
    ) {
        DeliveryLogDocument anchor = new DeliveryLogDocument(
                null,
                "dlv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                "rm:" + userId + ":" + radar.radarId() + ":" + event.eventId() + ":in_app:origin",
                userId,
                radar.radarId(),
                radar.name(),
                event.eventId(),
                event.title(),
                event.summaryLead(),
                event.channelKey(),
                CHANNEL_IN_APP,
                1.0,
                List.of("源事件锚点"),
                "sent",
                null,
                1,
                null,
                now,
                now,
                "0.5"
        );
        try {
            deliveryLogRepository.save(anchor);
        } catch (DuplicateKeyException ignored) {
            // Idempotent anchor already exists.
        }
    }

    private void publishRadarUpserted(RadarRuleDocument radar) {
        RadarSyncPayload payload = new RadarSyncPayload(
                radar.radarId(),
                radar.userId(),
                radar.name(),
                radar.semanticQuery() != null ? radar.semanticQuery() : "",
                radar.keywords() != null ? radar.keywords() : List.of(),
                radar.entities() != null ? radar.entities() : List.of(),
                radar.channelKeys() != null ? radar.channelKeys() : List.of(),
                radar.minMatchScore(),
                radar.enabled()
        );
        try {
            String payloadJson = objectMapper.writeValueAsString(payload);
            radarSyncPublisher.publishRadarSync(StreamEnvelope.radarSync("radar.upserted", null, payloadJson));
        } catch (JsonProcessingException ex) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "failed to serialize radar sync payload");
        }
    }

    private static boolean isUnreadLog(Document doc, Instant lastViewedAt) {
        if (doc.get("read_at") != null) {
            return false;
        }
        if (lastViewedAt == null) {
            return true;
        }
        Instant createdAt = readInstant(doc.get("created_at"));
        return createdAt != null && createdAt.isAfter(lastViewedAt);
    }

    private static Instant readInstant(Object raw) {
        if (raw instanceof Instant instant) {
            return instant;
        }
        if (raw instanceof Date date) {
            return date.toInstant();
        }
        return null;
    }

    private static RadarDigestResponse toDigestResponse(
            RadarRuleDocument.RadarDigestSnapshot snapshot,
            boolean cached
    ) {
        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(snapshot.summary())) {
            return new RadarDigestResponse(
                    snapshot.digestId(),
                    "该简报涉及受限内容，暂不展示。",
                    List.of(),
                    List.of(),
                    0,
                    List.of(),
                    cached,
                    snapshot.generatedAt()
            );
        }
        List<RadarDigestKeyChangeDto> keyChanges = snapshot.keyChanges() == null
                ? List.of()
                : snapshot.keyChanges().stream()
                        .filter(kc -> kc != null && !BuiltInSensitiveWordGuard.hasHardBlockSignal(kc.fact()))
                        .map(kc -> new RadarDigestKeyChangeDto(
                                BuiltInSensitiveWordGuard.sanitizeLeaderNames(kc.fact()),
                                kc.eventId(),
                                kc.citeId()
                        ))
                        .toList();
        Map<String, String> keyChangeEventByCiteId = new LinkedHashMap<>();
        for (RadarDigestKeyChangeDto kc : keyChanges) {
            if (kc.citeId() != null && !kc.citeId().isBlank()
                    && kc.eventId() != null && !kc.eventId().isBlank()) {
                keyChangeEventByCiteId.putIfAbsent(kc.citeId(), kc.eventId());
            }
        }
        List<CitationDto> citations = snapshot.citations() == null
                ? List.of()
                : snapshot.citations().stream()
                        .filter(c -> c != null && !BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(c.title(), c.verbatimQuote()))
                        .map(c -> {
                            String resolvedEventId = c.resolvedEventId();
                            if (resolvedEventId == null && c.citeId() != null) {
                                resolvedEventId = keyChangeEventByCiteId.get(c.citeId());
                            }
                            return new CitationDto(
                                    c.citeId(),
                                    c.articleId(),
                                    c.url(),
                                    c.sourceName(),
                                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.title()),
                                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(c.verbatimQuote()),
                                    resolvedEventId
                            );
                        })
                        .toList();
        return new RadarDigestResponse(
                snapshot.digestId(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(snapshot.summary()),
                keyChanges,
                citations,
                snapshot.coveredEventCount(),
                snapshot.sourceEventIds() != null ? snapshot.sourceEventIds() : List.of(),
                cached,
                snapshot.generatedAt()
        );
    }

    static String deriveRadarName(String title) {
        String cleaned = title == null ? "事件追踪" : title.trim().replaceAll("\\s+", " ");
        if (cleaned.isEmpty()) {
            return "事件追踪";
        }
        if (cleaned.length() <= MAX_RADAR_NAME_LEN) {
            return cleaned;
        }
        String truncated = cleaned.substring(0, MAX_RADAR_NAME_LEN);
        if (Character.isDigit(cleaned.charAt(MAX_RADAR_NAME_LEN))) {
            truncated = TRAILING_DANGLING_DECIMAL_DOT.matcher(truncated).replaceAll("");
        }
        truncated = TRAILING_DANGLING_PUNCT.matcher(truncated).replaceAll("").trim();
        return truncated.isEmpty() ? cleaned.substring(0, MAX_RADAR_NAME_LEN).trim() : truncated;
    }

    static String deriveSemanticQuery(String title, String summaryLead) {
        String left = title == null ? "" : title.trim();
        String right = summaryLead == null ? "" : summaryLead.trim();
        String combined = (left + " " + right).trim().replaceAll("\\s+", " ");
        if (combined.length() <= MAX_SEMANTIC_QUERY_LEN) {
            return combined;
        }
        return combined.substring(0, MAX_SEMANTIC_QUERY_LEN);
    }

    static List<String> deriveKeywords(EventDocument event) {
        if (event == null) {
            return List.of();
        }
        LinkedHashSet<String> keywords = new LinkedHashSet<>();
        Set<String> seenLower = new LinkedHashSet<>();

        List<String> titleClauses = splitClauses(event.title());
        List<String> summaryClauses = splitClauses(event.summaryLead());

        // 1. Highest priority: domain acronyms, ASCII entities & compound CJK+ASCII terms from title.
        extractAsciiAndCompounds(titleClauses, keywords, seenLower);
        // 2. Meaningful Chinese noun/entity phrases from title.
        extractChinesePhrases(titleClauses, keywords, seenLower);
        // 3. Domain acronyms/compounds and meaningful Chinese phrases from summary lead.
        extractAsciiAndCompounds(summaryClauses, keywords, seenLower);
        extractChinesePhrases(summaryClauses, keywords, seenLower);
        // 4. Fallback: filtered key_metrics.label only when title + summary leave spare slots.
        if (keywords.size() < MAX_KEYWORDS && event.keyMetrics() != null) {
            for (EventDocument.KeyMetric metric : event.keyMetrics()) {
                if (keywords.size() >= MAX_KEYWORDS) {
                    break;
                }
                if (metric == null || metric.label() == null || metric.label().isBlank()) {
                    continue;
                }
                String rawLabel = metric.label().trim();
                if (isNoiseKeyword(rawLabel)) {
                    continue;
                }
                List<String> metricClauses = splitClauses(rawLabel);
                extractAsciiAndCompounds(metricClauses, keywords, seenLower);
                extractChinesePhrases(metricClauses, keywords, seenLower);
            }
        }
        return List.copyOf(keywords);
    }

    static boolean isNoiseKeyword(String raw) {
        if (raw == null) {
            return true;
        }
        String token = raw.trim();
        if (token.length() < 2 || token.length() > MAX_KEYWORD_LEN) {
            return true;
        }
        if (!CONTAINS_LETTER_OR_CJK.matcher(token).find()) {
            return true;
        }
        if (PURE_NUMERIC_OR_DATE_TOKEN.matcher(token).matches()) {
            return true;
        }
        if (DATE_FRAGMENT_TOKEN.matcher(token).matches()) {
            return true;
        }
        if (GENERIC_METRIC_LABELS.contains(token) || STOP_TOKENS.contains(token)) {
            return true;
        }
        return ENGLISH_STOP_TOKENS.contains(token.toLowerCase(Locale.ROOT));
    }

    private static List<String> splitClauses(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String withoutNumbers = NUMERIC_DATE_STRIP_PATTERN.matcher(text).replaceAll(" ");
        String[] rawParts = CLAUSE_SPLIT_PATTERN.split(withoutNumbers);
        List<String> clauses = new ArrayList<>();
        for (String rawPart : rawParts) {
            String cleaned = cleanClause(rawPart);
            if (cleaned.length() < 2) {
                continue;
            }
            for (String atomic : ATOMIC_PHRASE_LOOKAHEAD_SPLIT.split(cleaned)) {
                String trimmed = cleanClause(atomic);
                if (trimmed.length() >= 2) {
                    clauses.add(trimmed);
                }
            }
        }
        return clauses;
    }

    private static String cleanClause(String raw) {
        if (raw == null) {
            return "";
        }
        String current = raw.trim();
        while (current.length() > 2) {
            String next = LEADING_PARTICLE_PATTERN.matcher(current).replaceFirst("").trim();
            if (next.length() < 2 || next.equals(current)) {
                break;
            }
            current = next;
        }
        if (current.length() > 2) {
            String stripped = TRAILING_PARTICLE_PATTERN.matcher(current).replaceFirst("").trim();
            if (stripped.length() >= 2) {
                current = stripped;
            }
        }
        return current;
    }

    private static void extractAsciiAndCompounds(
            List<String> clauses,
            Set<String> keywords,
            Set<String> seenLower
    ) {
        for (String clause : clauses) {
            if (keywords.size() >= MAX_KEYWORDS) {
                return;
            }
            Matcher asciiMatcher = ASCII_ENTITY_PATTERN.matcher(clause);
            while (asciiMatcher.find() && keywords.size() < MAX_KEYWORDS) {
                addToken(keywords, seenLower, asciiMatcher.group());
            }
        }
        for (String clause : clauses) {
            if (keywords.size() >= MAX_KEYWORDS) {
                return;
            }
            Matcher prefixMatcher = CJK_PREFIX_ASCII_PATTERN.matcher(clause);
            while (prefixMatcher.find() && keywords.size() < MAX_KEYWORDS) {
                String cjkPrefix = prefixMatcher.group(1);
                String asciiPart = prefixMatcher.group(2);
                if (!DATE_FRAGMENT_TOKEN.matcher(cjkPrefix).matches()
                        && !isNoiseKeyword(asciiPart)) {
                    addToken(keywords, seenLower, cjkPrefix + asciiPart);
                }
            }
            Matcher suffixMatcher = ASCII_CJK_SUFFIX_PATTERN.matcher(clause);
            while (suffixMatcher.find() && keywords.size() < MAX_KEYWORDS) {
                String asciiPart = suffixMatcher.group(1);
                String cjkSuffix = suffixMatcher.group(2);
                if (!STOP_TOKENS.contains(cjkSuffix)
                        && !DATE_FRAGMENT_TOKEN.matcher(cjkSuffix).matches()
                        && !isNoiseKeyword(asciiPart)) {
                    addToken(keywords, seenLower, asciiPart + cjkSuffix);
                }
            }
        }
    }

    private static void extractChinesePhrases(
            List<String> clauses,
            Set<String> keywords,
            Set<String> seenLower
    ) {
        for (String clause : clauses) {
            if (keywords.size() >= MAX_KEYWORDS) {
                return;
            }
            if (PURE_CJK_PATTERN.matcher(clause).matches()) {
                if (clause.length() <= MAX_CJK_PHRASE_LEN) {
                    addToken(keywords, seenLower, clause);
                }
                continue;
            }
            Matcher cjkMatcher = CJK_SEGMENT_PATTERN.matcher(clause);
            while (cjkMatcher.find() && keywords.size() < MAX_KEYWORDS) {
                String segment = cleanClause(cjkMatcher.group());
                if (segment.length() <= MAX_CJK_PHRASE_LEN) {
                    addToken(keywords, seenLower, segment);
                }
            }
        }
    }

    private static void addToken(Set<String> keywords, Set<String> seenLower, String raw) {
        if (keywords.size() >= MAX_KEYWORDS || raw == null) {
            return;
        }
        String token = raw.trim();
        if (isNoiseKeyword(token)) {
            return;
        }
        String key = token.toLowerCase(Locale.ROOT);
        if (seenLower.add(key)) {
            keywords.add(token);
        }
    }

    private record RadarStats(
            int unreadCount,
            int totalMatchedCount,
            List<RadarActivityPointDto> activity7d
    ) {
    }
}
