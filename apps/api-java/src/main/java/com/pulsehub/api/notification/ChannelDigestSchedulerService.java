package com.pulsehub.api.notification;

import com.pulsehub.api.api.dto.ChannelDigestNowResponse;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.service.ComplianceLexiconService;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Zero-token channel-level scheduled &amp; on-demand digest aggregator.
 * Reuses sanitized Stage-2 {@code events} fields ({@code title}, {@code summary_lead}, source count)
 * with Fail-Closed verification and atomic {@code last_digest_sent_day} CAS claiming.
 */
@Service
public class ChannelDigestSchedulerService {

    public static final String ALERT_TYPE_CHANNEL_DIGEST = "channel_digest";

    private static final Logger log = LoggerFactory.getLogger(ChannelDigestSchedulerService.class);
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    private static final Set<String> EXCLUDED_ALERT_TYPES = Set.of(
            "report_ready", "report_failed", ALERT_TYPE_CHANNEL_DIGEST
    );
    private static final int MAX_EVENTS_PER_RADAR = 5;
    private static final int MAX_EVENTS_TOTAL = 20;
    private static final int MAX_SUMMARY_CHARS = 120;
    private static final int MAX_RADAR_HEADER_CHARS = 140;

    private final MongoTemplate mongoTemplate;
    private final NotificationChannelRepository channelRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final EventRepository eventRepository;
    private final EventClusterRepository eventClusterRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final UserRepository userRepository;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final ExternalNotificationDispatcher dispatcher;
    private final PulseHubProperties properties;
    private final ComplianceLexiconService complianceLexiconService;
    private final Clock clock;

    @Autowired
    public ChannelDigestSchedulerService(
            MongoTemplate mongoTemplate,
            NotificationChannelRepository channelRepository,
            RadarRuleRepository radarRuleRepository,
            EventRepository eventRepository,
            ObjectProvider<EventClusterRepository> eventClusterRepositoryProvider,
            DeliveryLogRepository deliveryLogRepository,
            UserRepository userRepository,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            ExternalNotificationDispatcher dispatcher,
            PulseHubProperties properties,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                mongoTemplate,
                channelRepository,
                radarRuleRepository,
                eventRepository,
                eventClusterRepositoryProvider != null ? eventClusterRepositoryProvider.getIfAvailable() : null,
                deliveryLogRepository,
                userRepository,
                quotaService,
                rateLimiter,
                dispatcher,
                properties,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                Clock.systemUTC()
        );
    }

    ChannelDigestSchedulerService(
            MongoTemplate mongoTemplate,
            NotificationChannelRepository channelRepository,
            RadarRuleRepository radarRuleRepository,
            EventRepository eventRepository,
            DeliveryLogRepository deliveryLogRepository,
            UserRepository userRepository,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            ExternalNotificationDispatcher dispatcher,
            PulseHubProperties properties,
            ComplianceLexiconService complianceLexiconService,
            Clock clock
    ) {
        this(
                mongoTemplate,
                channelRepository,
                radarRuleRepository,
                eventRepository,
                null,
                deliveryLogRepository,
                userRepository,
                quotaService,
                rateLimiter,
                dispatcher,
                properties,
                complianceLexiconService,
                clock
        );
    }

    ChannelDigestSchedulerService(
            MongoTemplate mongoTemplate,
            NotificationChannelRepository channelRepository,
            RadarRuleRepository radarRuleRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            DeliveryLogRepository deliveryLogRepository,
            UserRepository userRepository,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            ExternalNotificationDispatcher dispatcher,
            PulseHubProperties properties,
            ComplianceLexiconService complianceLexiconService,
            Clock clock
    ) {
        this.mongoTemplate = mongoTemplate;
        this.channelRepository = channelRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.eventRepository = eventRepository;
        this.eventClusterRepository = eventClusterRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.userRepository = userRepository;
        this.quotaService = quotaService;
        this.rateLimiter = rateLimiter;
        this.dispatcher = dispatcher;
        this.properties = properties;
        this.complianceLexiconService = complianceLexiconService;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Scheduled(fixedDelayString = "${pulsehub.channel-digest.poll-delay-ms:60000}")
    public void pollAndDeliverDueChannelDigests() {
        pollAndDeliverDueChannelDigests(clock.instant().atZone(SHANGHAI_ZONE));
    }

    void pollAndDeliverDueChannelDigests(ZonedDateTime nowShanghai) {
        String today = nowShanghai.toLocalDate().toString();
        String nowTime = nowShanghai.toLocalTime().format(TIME_FORMATTER);

        Query query = Query.query(
                Criteria.where("enabled").is(true)
                        .and("channel_type").nin("in_app", "rss")
        );
        List<NotificationChannelDocument> candidates = mongoTemplate.find(query, NotificationChannelDocument.class);
        if (candidates == null || candidates.isEmpty()) {
            return;
        }

        for (NotificationChannelDocument channel : candidates) {
            if (!NotificationChannelDocument.PUSH_MODE_DIGEST_ONLY.equals(channel.effectivePushMode())) {
                continue;
            }
            if (!isDue(channel, nowShanghai, today, nowTime)) {
                continue;
            }

            Query claimQuery = Query.query(
                    Criteria.where("channel_config_id").is(channel.channelConfigId())
                            .and("enabled").is(true)
                            .and("last_digest_sent_day").ne(today)
            );
            Update claimUpdate = new Update()
                    .set("last_digest_sent_day", today)
                    .set("updated_at", nowShanghai.toInstant());

            NotificationChannelDocument claimed = mongoTemplate.findAndModify(
                    claimQuery,
                    claimUpdate,
                    FindAndModifyOptions.options().returnNew(true),
                    NotificationChannelDocument.class
            );
            if (claimed == null) {
                continue;
            }

            try {
                deliverScheduledDigest(claimed, nowShanghai, today);
            } catch (Exception ex) {
                log.warn("Scheduled channel digest failed channel_config_id={} error={}",
                        claimed.channelConfigId(), ex.getMessage());
            }
        }
    }

    public ChannelDigestNowResponse sendDigestNow(AuthenticatedUser user, String channelConfigId) {
        NotificationChannelDocument channel = channelRepository
                .findByChannelConfigIdAndUserId(channelConfigId, user.userId())
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "notification channel not found"));

        if ("in_app".equals(channel.channelType()) || "rss".equals(channel.channelType())) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "内置站内或 RSS 渠道不支持发送汇总消息");
        }
        if (!channel.enabled()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "该推送渠道已停用，请先启用后再试");
        }

        rateLimiter.checkAllowed(RateLimitPolicies.CHANNEL_TEST, user.userId());

        ZonedDateTime nowShanghai = clock.instant().atZone(SHANGHAI_ZONE);
        DigestAssembly assembly = assembleDigest(user.userId(), channel, nowShanghai);
        if (assembly.eventCount() == 0) {
            return new ChannelDigestNowResponse(
                    false,
                    0,
                    0,
                    "最近周期内暂无新增已审校雷达命中，未发送空汇总"
            );
        }

        quotaService.consume(user.userId(), user.planTier(), QuotaMetric.WEBHOOK_PUSHES);

        ExternalNotificationDispatcher.DispatchResult result = dispatcher.dispatch(
                channel,
                assembly.subject(),
                assembly.body(),
                "渠道凭据解密失败，请重新保存渠道配置",
                "渠道目标配置缺失"
        );

        String idempotencyKey = "ch_digest_manual:" + channel.channelConfigId() + ":"
                + NotificationChannelService.generateHexToken(6);
        saveDigestLog(
                idempotencyKey,
                user.userId(),
                channel,
                assembly,
                result.delivered() ? "sent" : "failed",
                1,
                result.errorMessage(),
                result.delivered() ? nowShanghai.toInstant() : null,
                nowShanghai.toInstant()
        );

        String msg = result.delivered()
                ? ("汇总已发送（覆盖 " + assembly.radarCount() + " 个雷达、" + assembly.eventCount() + " 条事件）")
                : (result.errorMessage() != null && !result.errorMessage().isBlank()
                        ? result.errorMessage()
                        : "汇总发送失败，请检查渠道配置");
        return new ChannelDigestNowResponse(result.delivered(), assembly.eventCount(), assembly.radarCount(), msg);
    }

    private void deliverScheduledDigest(
            NotificationChannelDocument channel,
            ZonedDateTime nowShanghai,
            String today
    ) {
        Optional<UserDocument> userOpt = userRepository.findByUserId(channel.userId());
        if (userOpt.isEmpty() || !"active".equals(userOpt.get().status())) {
            return;
        }
        UserDocument user = userOpt.get();

        DigestAssembly assembly = assembleDigest(user.userId(), channel, nowShanghai);
        if (assembly.eventCount() == 0) {
            log.debug("Skipping empty channel digest channel_config_id={} day={}",
                    channel.channelConfigId(), today);
            return;
        }

        String idempotencyKey = "ch_digest:" + channel.channelConfigId() + ":" + today;
        try {
            quotaService.consume(user.userId(), user.planTier(), QuotaMetric.WEBHOOK_PUSHES);
        } catch (PulseHubException ex) {
            if (ex.getErrorCode() == ErrorCode.QUOTA_EXCEEDED) {
                saveDigestLog(
                        idempotencyKey,
                        user.userId(),
                        channel,
                        assembly,
                        "skipped",
                        0,
                        "webhook_pushes quota exceeded",
                        null,
                        nowShanghai.toInstant()
                );
                return;
            }
            throw ex;
        }

        ExternalNotificationDispatcher.DispatchResult result = dispatcher.dispatch(
                channel,
                assembly.subject(),
                assembly.body(),
                "encrypted target decrypt failed",
                "missing encrypted target"
        );
        saveDigestLog(
                idempotencyKey,
                user.userId(),
                channel,
                assembly,
                result.delivered() ? "sent" : "failed",
                1,
                result.errorMessage(),
                result.delivered() ? nowShanghai.toInstant() : null,
                nowShanghai.toInstant()
        );
    }

    static boolean isDue(
            NotificationChannelDocument channel,
            ZonedDateTime nowShanghai,
            String today,
            String nowTime
    ) {
        if (today.equals(channel.lastDigestSentDay())) {
            return false;
        }
        if (nowTime.compareTo(channel.effectiveDigestTime()) < 0) {
            return false;
        }
        DayOfWeek dow = nowShanghai.getDayOfWeek();
        return switch (channel.effectiveDigestFrequency()) {
            case NotificationChannelDocument.DIGEST_FREQ_WEEKDAYS ->
                    dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY;
            case NotificationChannelDocument.DIGEST_FREQ_WEEKLY_MONDAY ->
                    dow == DayOfWeek.MONDAY;
            default -> true;
        };
    }

    static Instant resolveWindowStart(NotificationChannelDocument channel, ZonedDateTime nowShanghai) {
        return switch (channel.effectiveDigestFrequency()) {
            case NotificationChannelDocument.DIGEST_FREQ_WEEKDAYS ->
                    nowShanghai.getDayOfWeek() == DayOfWeek.MONDAY
                            ? nowShanghai.toInstant().minus(Duration.ofHours(72))
                            : nowShanghai.toInstant().minus(Duration.ofHours(24));
            case NotificationChannelDocument.DIGEST_FREQ_WEEKLY_MONDAY ->
                    nowShanghai.toInstant().minus(Duration.ofDays(7));
            default -> nowShanghai.toInstant().minus(Duration.ofHours(24));
        };
    }

    private DigestAssembly assembleDigest(
            String userId,
            NotificationChannelDocument channel,
            ZonedDateTime nowShanghai
    ) {
        Instant windowStart = resolveWindowStart(channel, nowShanghai);
        List<RadarRuleDocument> userRadars = radarRuleRepository.findByUserIdOrderByCreatedAtDesc(userId);
        if (userRadars == null || userRadars.isEmpty()) {
            return DigestAssembly.empty();
        }

        Map<String, RadarRuleDocument> allowedRadars = new LinkedHashMap<>();
        for (RadarRuleDocument radar : userRadars) {
            if (radar == null || !radar.enabled()) {
                continue;
            }
            List<String> scopedIds = radar.notificationChannelIds();
            if (scopedIds != null && !scopedIds.isEmpty() && !scopedIds.contains(channel.channelConfigId())) {
                continue;
            }
            allowedRadars.put(radar.radarId(), radar);
        }
        if (allowedRadars.isEmpty()) {
            return DigestAssembly.empty();
        }

        Query logQuery = Query.query(
                Criteria.where("user_id").is(userId)
                        .and("channel_type").is("in_app")
                        .and("created_at").gte(windowStart)
                        .and("alert_type").nin("report_ready", "report_failed", ALERT_TYPE_CHANNEL_DIGEST)
        ).with(Sort.by(Sort.Order.desc("created_at")));
        List<DeliveryLogDocument> logs = mongoTemplate.find(logQuery, DeliveryLogDocument.class);
        if (logs == null || logs.isEmpty()) {
            return DigestAssembly.empty();
        }

        List<DeliveryLogDocument> eligibleLogs = new ArrayList<>();
        Set<String> candidateEventIds = new LinkedHashSet<>();
        for (DeliveryLogDocument entry : logs) {
            if (entry == null || entry.radarId() == null || entry.eventId() == null || entry.eventId().isBlank()) {
                continue;
            }
            if (EXCLUDED_ALERT_TYPES.contains(entry.effectiveAlertType())) {
                continue;
            }
            if (!allowedRadars.containsKey(entry.radarId())) {
                continue;
            }
            eligibleLogs.add(entry);
            candidateEventIds.add(entry.eventId());
        }
        if (candidateEventIds.isEmpty()) {
            return DigestAssembly.empty();
        }

        DynamicRulesSnapshot rules = complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;

        List<EventDocument> passedDocs = eventRepository.findByEventIdInAndSafetyStatus(
                candidateEventIds, SafetyStatus.PASSED.getValue()
        );
        Map<String, EventDocument> candidateEvents = new HashMap<>();
        Set<String> clusterIds = new HashSet<>();
        if (passedDocs != null) {
            for (EventDocument ev : passedDocs) {
                if (ev == null || !SafetyStatus.isPassed(ev.safetyStatus())) {
                    continue;
                }
                if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, ev.title(), ev.summaryLead())
                        || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(ev.title(), rules)
                        || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(ev.summaryLead(), rules)) {
                    continue;
                }
                candidateEvents.put(ev.eventId(), ev);
                String clusterId = (ev.clusterId() != null && !ev.clusterId().isBlank())
                        ? ev.clusterId()
                        : ev.eventId();
                if (clusterId != null && !clusterId.isBlank()) {
                    clusterIds.add(clusterId);
                }
            }
        }
        if (candidateEvents.isEmpty()) {
            return DigestAssembly.empty();
        }

        Map<String, EventDocument> passedEvents = new HashMap<>();
        if (eventClusterRepository != null) {
            Map<String, EventClusterDocument> clusterById = new HashMap<>();
            List<EventClusterDocument> clusters = eventClusterRepository.findByClusterIdIn(clusterIds);
            if (clusters != null) {
                for (EventClusterDocument cluster : clusters) {
                    if (cluster != null && cluster.clusterId() != null) {
                        clusterById.put(cluster.clusterId(), cluster);
                    }
                }
            }
            for (EventDocument ev : candidateEvents.values()) {
                String clusterId = (ev.clusterId() != null && !ev.clusterId().isBlank())
                        ? ev.clusterId()
                        : ev.eventId();
                EventClusterDocument cluster = clusterId != null ? clusterById.get(clusterId) : null;
                if (cluster == null || !SafetyStatus.isPassed(cluster.safetyStatus())) {
                    continue;
                }
                if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, cluster.representativeTitle())
                        || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(cluster.representativeTitle(), rules)) {
                    continue;
                }
                passedEvents.put(ev.eventId(), ev);
            }
        } else {
            passedEvents.putAll(candidateEvents);
        }
        if (passedEvents.isEmpty()) {
            return DigestAssembly.empty();
        }

        Map<String, List<EventDocument>> groupedByRadar = new LinkedHashMap<>();
        Map<String, Set<String>> seenPerRadar = new HashMap<>();
        int totalEvents = 0;

        String firstRadarId = null;
        String firstRadarName = null;
        String firstEventId = null;
        String firstEventTitle = null;
        String firstChannelKey = null;

        for (DeliveryLogDocument entry : eligibleLogs) {
            if (totalEvents >= MAX_EVENTS_TOTAL) {
                break;
            }
            EventDocument ev = passedEvents.get(entry.eventId());
            if (ev == null) {
                continue;
            }
            Set<String> seen = seenPerRadar.computeIfAbsent(entry.radarId(), k -> new HashSet<>());
            if (!seen.add(ev.eventId())) {
                continue;
            }
            List<EventDocument> bucket = groupedByRadar.computeIfAbsent(entry.radarId(), k -> new ArrayList<>());
            if (bucket.size() >= MAX_EVENTS_PER_RADAR) {
                continue;
            }
            bucket.add(ev);
            totalEvents++;

            if (firstEventId == null) {
                RadarRuleDocument radar = allowedRadars.get(entry.radarId());
                firstRadarId = entry.radarId();
                firstRadarName = BuiltInSensitiveWordGuard.sanitizeLeaderNames(radar.name());
                firstEventId = ev.eventId();
                firstEventTitle = BuiltInSensitiveWordGuard.sanitizeLeaderNames(ev.title());
                firstChannelKey = ev.channelKey();
            }
        }

        if (totalEvents == 0 || groupedByRadar.isEmpty()) {
            return DigestAssembly.empty();
        }

        int radarCount = groupedByRadar.size();
        LocalDate todayDate = nowShanghai.toLocalDate();
        String periodLabel = switch (channel.effectiveDigestFrequency()) {
            case NotificationChannelDocument.DIGEST_FREQ_WEEKDAYS -> "工作日汇总";
            case NotificationChannelDocument.DIGEST_FREQ_WEEKLY_MONDAY -> "本周汇总";
            default -> "每日汇总";
        };
        String subject = "【PulseHub 情报" + periodLabel + "】" + todayDate
                + "（" + radarCount + " 个雷达 / " + totalEvents + " 条进展）";

        StringBuilder sb = new StringBuilder();
        sb.append("【PulseHub 脉络智汇 · 情报").append(periodLabel).append("】\n");
        sb.append("日期：").append(todayDate)
                .append("  |  覆盖 ").append(radarCount)
                .append(" 个关注雷达、").append(totalEvents).append(" 条已审校事件\n\n");

        for (Map.Entry<String, List<EventDocument>> group : groupedByRadar.entrySet()) {
            RadarRuleDocument radar = allowedRadars.get(group.getKey());
            String safeRadarName = BuiltInSensitiveWordGuard.sanitizeLeaderNames(radar.name());
            sb.append("▸ ").append(safeRadarName).append("（").append(group.getValue().size()).append(" 条）\n");

            String headerDigest = resolveFreshRadarDigestHeader(radar, todayDate, rules);
            if (headerDigest != null) {
                sb.append("  摘要：").append(headerDigest).append("\n");
            }

            for (EventDocument ev : group.getValue()) {
                String safeTitle = BuiltInSensitiveWordGuard.sanitizeLeaderNames(ev.title());
                int sourceCount = resolveSourceCount(ev);
                sb.append("  • ").append(safeTitle);
                if (sourceCount > 0) {
                    sb.append("（").append(sourceCount).append(" 源）");
                }
                sb.append("\n");

                String cleanSummary = cleanSnippet(ev.summaryLead(), MAX_SUMMARY_CHARS);
                if (!cleanSummary.isEmpty()) {
                    sb.append("    ").append(cleanSummary).append("\n");
                }
                sb.append("    ").append(properties.webBaseUrl()).append("/events/").append(ev.eventId()).append("\n");
            }
            sb.append("\n");
        }

        sb.append("前往 PulseHub 查看完整情报脉络：").append(properties.webBaseUrl());

        return new DigestAssembly(
                radarCount,
                totalEvents,
                subject,
                sb.toString().trim(),
                firstRadarId,
                firstRadarName,
                firstEventId,
                firstEventTitle,
                firstChannelKey
        );
    }

    private static String resolveFreshRadarDigestHeader(
            RadarRuleDocument radar,
            LocalDate todayDate,
            DynamicRulesSnapshot rules
    ) {
        RadarRuleDocument.RadarDigestSnapshot snap = radar.latestDigest();
        if (snap == null || snap.generatedAt() == null || snap.summary() == null || snap.summary().isBlank()) {
            return null;
        }
        if (!snap.generatedAt().atZone(SHANGHAI_ZONE).toLocalDate().equals(todayDate)) {
            return null;
        }
        if (BuiltInSensitiveWordGuard.hasHardBlockSignal(snap.summary(), rules)
                || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(snap.summary(), rules)) {
            return null;
        }
        String snippet = cleanSnippet(snap.summary(), MAX_RADAR_HEADER_CHARS);
        return snippet.isEmpty() ? null : snippet;
    }

    private static String cleanSnippet(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String cleaned = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                EditorialTextUtils.stripInlineCitations(raw));
        return EditorialTextUtils.smartTruncate(cleaned, maxLen);
    }

    private static int resolveSourceCount(EventDocument ev) {
        if (ev.distinctSources() > 0) {
            return ev.distinctSources();
        }
        return ev.sourceNames() != null ? ev.sourceNames().size() : 0;
    }

    private void saveDigestLog(
            String idempotencyKey,
            String userId,
            NotificationChannelDocument channel,
            DigestAssembly assembly,
            String status,
            int attemptCount,
            String errorMessage,
            Instant sentAt,
            Instant createdAt
    ) {
        DeliveryLogDocument doc = new DeliveryLogDocument(
                null,
                "dlv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                idempotencyKey,
                userId,
                assembly.firstRadarId(),
                assembly.firstRadarName() != null ? assembly.firstRadarName() : "渠道汇总",
                assembly.firstEventId(),
                assembly.subject(),
                "共涵盖 " + assembly.radarCount() + " 个雷达、" + assembly.eventCount() + " 条已审校事件",
                assembly.firstChannelKey() != null ? assembly.firstChannelKey() : "",
                channel.channelType(),
                channel.channelConfigId(),
                0.0,
                List.of(),
                status,
                null,
                attemptCount,
                errorMessage,
                sentAt,
                createdAt,
                DeliveryLogDocument.CURRENT_SCHEMA_VERSION,
                ALERT_TYPE_CHANNEL_DIGEST,
                null
        );
        try {
            deliveryLogRepository.save(doc);
        } catch (DuplicateKeyException ignored) {
            log.debug("Duplicate channel digest log skipped key={}", idempotencyKey);
        }
    }

    private record DigestAssembly(
            int radarCount,
            int eventCount,
            String subject,
            String body,
            String firstRadarId,
            String firstRadarName,
            String firstEventId,
            String firstEventTitle,
            String firstChannelKey
    ) {
        static DigestAssembly empty() {
            return new DigestAssembly(0, 0, "", "", null, null, null, null, null);
        }
    }
}
