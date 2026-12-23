package com.pulsehub.api.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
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
import com.pulsehub.api.messaging.RadarMatchPayload;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.SecretBox;
import com.pulsehub.api.service.ComplianceLexiconService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Processes {@code pulse:radar_matches} events with Fail-Closed safety verification,
 * external floodgates (backfill skip, digest_only skip, quiet hours, daily push limit),
 * atomic quota enforcement, and per-channel {@code uk_idempotency_key} deduplication.
 */
@Service
public class RadarMatchDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(RadarMatchDeliveryService.class);
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");

    private final ObjectMapper objectMapper;
    private final EventRepository eventRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final UserRepository userRepository;
    private final NotificationChannelRepository channelRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final MongoTemplate mongoTemplate;
    private final QuotaService quotaService;
    private final ExternalNotificationDispatcher dispatcher;
    private final PulseHubProperties properties;
    private final ComplianceLexiconService complianceLexiconService;
    private final Clock clock;

    @Autowired
    public RadarMatchDeliveryService(
            ObjectMapper objectMapper,
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            UserRepository userRepository,
            NotificationChannelRepository channelRepository,
            DeliveryLogRepository deliveryLogRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SecretBox secretBox,
            WebhookClient webhookClient,
            MailSender mailSender,
            PulseHubProperties properties,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                objectMapper,
                eventRepository,
                radarRuleRepository,
                userRepository,
                channelRepository,
                deliveryLogRepository,
                mongoTemplate,
                quotaService,
                secretBox,
                webhookClient,
                mailSender,
                properties,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                Clock.systemUTC()
        );
    }

    public RadarMatchDeliveryService(
            ObjectMapper objectMapper,
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            UserRepository userRepository,
            NotificationChannelRepository channelRepository,
            DeliveryLogRepository deliveryLogRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SecretBox secretBox,
            WebhookClient webhookClient,
            MailSender mailSender,
            PulseHubProperties properties
    ) {
        this(
                objectMapper,
                eventRepository,
                radarRuleRepository,
                userRepository,
                channelRepository,
                deliveryLogRepository,
                mongoTemplate,
                quotaService,
                secretBox,
                webhookClient,
                mailSender,
                properties,
                (ComplianceLexiconService) null,
                Clock.systemUTC()
        );
    }

    public RadarMatchDeliveryService(
            ObjectMapper objectMapper,
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            UserRepository userRepository,
            NotificationChannelRepository channelRepository,
            DeliveryLogRepository deliveryLogRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SecretBox secretBox,
            WebhookClient webhookClient,
            MailSender mailSender,
            PulseHubProperties properties,
            ComplianceLexiconService complianceLexiconService
    ) {
        this(
                objectMapper,
                eventRepository,
                radarRuleRepository,
                userRepository,
                channelRepository,
                deliveryLogRepository,
                mongoTemplate,
                quotaService,
                secretBox,
                webhookClient,
                mailSender,
                properties,
                complianceLexiconService,
                Clock.systemUTC()
        );
    }

    RadarMatchDeliveryService(
            ObjectMapper objectMapper,
            EventRepository eventRepository,
            RadarRuleRepository radarRuleRepository,
            UserRepository userRepository,
            NotificationChannelRepository channelRepository,
            DeliveryLogRepository deliveryLogRepository,
            MongoTemplate mongoTemplate,
            QuotaService quotaService,
            SecretBox secretBox,
            WebhookClient webhookClient,
            MailSender mailSender,
            PulseHubProperties properties,
            ComplianceLexiconService complianceLexiconService,
            Clock clock
    ) {
        this.objectMapper = objectMapper;
        this.eventRepository = eventRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.userRepository = userRepository;
        this.channelRepository = channelRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.mongoTemplate = mongoTemplate;
        this.quotaService = quotaService;
        this.dispatcher = new ExternalNotificationDispatcher(secretBox, mailSender, webhookClient);
        this.properties = properties;
        this.complianceLexiconService = complianceLexiconService;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public void processMatchEnvelope(StreamEnvelope envelope) {
        if (envelope == null || envelope.payload() == null || envelope.payload().isBlank()) {
            return;
        }
        RadarMatchPayload match;
        try {
            match = objectMapper.readValue(envelope.payload(), RadarMatchPayload.class);
        } catch (Exception ex) {
            throw new IllegalArgumentException("invalid radar_match payload", ex);
        }
        if (isBlank(match.userId()) || isBlank(match.radarId()) || isBlank(match.eventId())) {
            log.warn("Dropping incomplete radar_match envelope event_id={}", envelope.eventId());
            return;
        }

        // HARD FAIL-CLOSED RECHECK: never deliver an event unless events.safety_status == "passed".
        Optional<EventDocument> eventOpt = eventRepository.findByEventIdAndSafetyStatus(
                match.eventId(),
                SafetyStatus.PASSED.getValue()
        );
        if (eventOpt.isEmpty() || !SafetyStatus.isPassed(eventOpt.get().safetyStatus())) {
            log.warn("Fail-Closed blocked radar delivery event_id={} user_id={} radar_id={}",
                    match.eventId(), match.userId(), match.radarId());
            return;
        }
        EventDocument event = eventOpt.get();

        Optional<RadarRuleDocument> radarOpt = radarRuleRepository.findByRadarIdAndUserId(match.radarId(), match.userId());
        if (radarOpt.isEmpty() || !radarOpt.get().enabled()) {
            return;
        }
        RadarRuleDocument radar = radarOpt.get();

        // Fail-Closed sensitive word check (built-in + dynamic) before dispatching any in-app or external notification.
        DynamicRulesSnapshot rules = dynamicRules();
        if (isMatchBlocked(event, radar, match, rules)) {
            log.warn("Compliance guard blocked radar delivery event_id={} user_id={} radar_id={}",
                    match.eventId(), match.userId(), match.radarId());
            return;
        }

        Optional<UserDocument> userOpt = userRepository.findByUserId(match.userId());
        if (userOpt.isEmpty() || !"active".equals(userOpt.get().status())) {
            return;
        }
        UserDocument user = userOpt.get();

        String matchKey = !isBlank(match.idempotencyKey())
                ? match.idempotencyKey()
                : "rm:" + match.userId() + ":" + match.radarId() + ":" + match.eventId();

        List<NotificationChannelDocument> channels = channelRepository
                .findByUserIdAndEnabledTrueOrderByCreatedAtAsc(user.userId());
        List<String> scopedExternalIds = radar.notificationChannelIds();
        boolean restrictExternal = scopedExternalIds != null && !scopedExternalIds.isEmpty();
        boolean isBackfill = match.isBackfillMatch();

        List<NotificationChannelDocument> pendingChannels = channels.stream()
                .filter(channel -> "in_app".equals(channel.channelType())
                        || !restrictExternal
                        || scopedExternalIds.contains(channel.channelConfigId()))
                // External floodgates 1 & 2: skip backfill & digest_only external pushes silently.
                .filter(channel -> "in_app".equals(channel.channelType())
                        || (!isBackfill && !NotificationChannelDocument.PUSH_MODE_DIGEST_ONLY.equals(channel.effectivePushMode())))
                .filter(channel -> !deliveryLogRepository.existsByIdempotencyKey(
                        buildDeliveryKey(matchKey, channel)))
                .toList();
        if (pendingChannels.isEmpty()) {
            log.debug("All enabled channels already delivered or skipped for match_key={}", matchKey);
            return;
        }

        try {
            quotaService.consume(user.userId(), user.planTier(), QuotaMetric.RADAR_MATCHES);
        } catch (PulseHubException ex) {
            if (ex.getErrorCode() == ErrorCode.QUOTA_EXCEEDED) {
                recordSkippedQuota(matchKey + ":quota:skipped", user, radar, event, match, "radar_matches quota exceeded");
                return;
            }
            throw ex;
        }

        touchRadarLastMatched(radar.radarId());

        for (NotificationChannelDocument channel : pendingChannels) {
            dispatchToChannel(matchKey, user, radar, event, match, channel);
        }
    }

    static boolean isInQuietHours(NotificationChannelDocument channel, LocalTime nowLocal) {
        if (!channel.effectiveQuietHoursEnabled()) {
            return false;
        }
        LocalTime start;
        LocalTime end;
        try {
            start = LocalTime.parse(channel.effectiveQuietStart());
            end = LocalTime.parse(channel.effectiveQuietEnd());
        } catch (Exception ex) {
            return false;
        }
        if (start.equals(end)) {
            return false;
        }
        if (start.isBefore(end)) {
            return !nowLocal.isBefore(start) && nowLocal.isBefore(end);
        }
        // Overnight window, e.g. 22:00..08:00
        return !nowLocal.isBefore(start) || nowLocal.isBefore(end);
    }

    private String buildDeliveryKey(String matchKey, NotificationChannelDocument channel) {
        return matchKey + ":" + channel.channelType() + ":" + channel.channelConfigId();
    }

    private void dispatchToChannel(
            String matchKey,
            UserDocument user,
            RadarRuleDocument radar,
            EventDocument event,
            RadarMatchPayload match,
            NotificationChannelDocument channel
    ) {
        String idempotencyKey = buildDeliveryKey(matchKey, channel);
        boolean isInApp = "in_app".equals(channel.channelType());
        Instant now = clock.instant();

        // Defense-in-depth for external backfill / digest_only skipping.
        if (!isInApp && (match.isBackfillMatch()
                || NotificationChannelDocument.PUSH_MODE_DIGEST_ONLY.equals(channel.effectivePushMode()))) {
            return;
        }

        String safeRadarName = BuiltInSensitiveWordGuard.sanitizeLeaderNames(radar.name());
        String safeTitle = BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.title());
        String safeSummaryLead = BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.summaryLead());
        List<String> safeMatchedTerms = match.matchedTerms() == null
                ? List.of()
                : match.matchedTerms().stream()
                        .map(BuiltInSensitiveWordGuard::sanitizeLeaderNames)
                        .toList();

        String safeAlertType = match.effectiveAlertType();
        String safeAlertReason = match.alertReason() != null
                ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(match.alertReason().trim())
                : null;

        DeliveryLogDocument initial = new DeliveryLogDocument(
                null,
                "dlv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                idempotencyKey,
                user.userId(),
                radar.radarId(),
                safeRadarName,
                event.eventId(),
                safeTitle,
                safeSummaryLead,
                !isBlank(match.channelKey()) ? match.channelKey() : event.channelKey(),
                channel.channelType(),
                channel.channelConfigId(),
                match.matchScore(),
                safeMatchedTerms,
                isInApp ? "sent" : "queued",
                null,
                isInApp ? 1 : 0,
                null,
                isInApp ? now : null,
                now,
                DeliveryLogDocument.CURRENT_SCHEMA_VERSION,
                safeAlertType,
                safeAlertReason
        );

        DeliveryLogDocument saved;
        try {
            saved = deliveryLogRepository.save(initial);
        } catch (DuplicateKeyException ex) {
            log.debug("Duplicate delivery skipped for idempotency_key={}", idempotencyKey);
            return;
        }

        if (isInApp) {
            return;
        }

        // External floodgate 3: quiet hours check BEFORE consuming webhook_pushes quota.
        ZonedDateTime nowShanghai = now.atZone(SHANGHAI_ZONE);
        if (isInQuietHours(channel, nowShanghai.toLocalTime())) {
            updateDeliveryStatus(saved.deliveryId(), "skipped", 0, "quiet_hours", null);
            return;
        }

        // External floodgate 4: per-channel daily push limit BEFORE consuming webhook_pushes quota.
        Integer dailyLimit = channel.dailyPushLimit();
        if (dailyLimit != null) {
            Instant startOfToday = nowShanghai.toLocalDate().atStartOfDay(SHANGHAI_ZONE).toInstant();
            long sentToday = mongoTemplate.count(
                    Query.query(Criteria.where("user_id").is(user.userId())
                            .and("channel_config_id").is(channel.channelConfigId())
                            .and("status").is("sent")
                            .and("sent_at").gte(startOfToday)),
                    DeliveryLogDocument.class
            );
            if (sentToday >= dailyLimit) {
                updateDeliveryStatus(saved.deliveryId(), "skipped", 0, "channel_daily_limit", null);
                return;
            }
        }

        try {
            quotaService.consume(user.userId(), user.planTier(), QuotaMetric.WEBHOOK_PUSHES);
        } catch (PulseHubException ex) {
            if (ex.getErrorCode() == ErrorCode.QUOTA_EXCEEDED) {
                updateDeliveryStatus(saved.deliveryId(), "skipped", 0, "webhook_pushes quota exceeded", null);
                return;
            }
            throw ex;
        }

        String alertPrefix = switch (safeAlertType) {
            case RadarMatchPayload.ALERT_EVOLUTION_UPDATE -> "【进展更新】";
            case RadarMatchPayload.ALERT_HEAT_SPIKE -> "【热度异动】";
            default -> "【PulseHub 追踪进展】";
        };
        String messageText = formatExternalNotification(
                alertPrefix, safeAlertReason, safeRadarName, safeTitle, safeSummaryLead, safeMatchedTerms, event, match
        );
        ExternalNotificationDispatcher.DispatchResult result = dispatcher.dispatch(
                channel,
                alertPrefix + safeRadarName + "：" + safeTitle,
                messageText,
                "encrypted target decrypt failed",
                "missing encrypted target"
        );

        updateDeliveryStatus(
                saved.deliveryId(),
                result.delivered() ? "sent" : "failed",
                1,
                result.errorMessage(),
                result.delivered() ? clock.instant() : null
        );
    }

    private void recordSkippedQuota(
            String idempotencyKey,
            UserDocument user,
            RadarRuleDocument radar,
            EventDocument event,
            RadarMatchPayload match,
            String reason
    ) {
        try {
            deliveryLogRepository.save(new DeliveryLogDocument(
                    null,
                    "dlv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                    idempotencyKey,
                    user.userId(),
                    radar.radarId(),
                    radar.name(),
                    event.eventId(),
                    event.title(),
                    event.summaryLead(),
                    !isBlank(match.channelKey()) ? match.channelKey() : event.channelKey(),
                    "in_app",
                    match.matchScore(),
                    match.matchedTerms() != null ? match.matchedTerms() : List.of(),
                    "skipped",
                    null,
                    0,
                    reason,
                    null,
                    clock.instant(),
                    DeliveryLogDocument.CURRENT_SCHEMA_VERSION
            ));
        } catch (DuplicateKeyException ignored) {
            // Already recorded
        }
    }

    private void touchRadarLastMatched(String radarId) {
        mongoTemplate.updateFirst(
                Query.query(Criteria.where("radar_id").is(radarId)),
                new Update().set("last_matched_at", clock.instant()),
                RadarRuleDocument.class
        );
    }

    private void updateDeliveryStatus(
            String deliveryId,
            String status,
            int attemptCount,
            String errorMessage,
            Instant sentAt
    ) {
        Update update = new Update()
                .set("status", status)
                .set("attempt_count", attemptCount)
                .set("error_message", errorMessage);
        if (sentAt != null) {
            update.set("sent_at", sentAt);
        }
        mongoTemplate.updateFirst(
                Query.query(Criteria.where("delivery_id").is(deliveryId)),
                update,
                DeliveryLogDocument.class
        );
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private static boolean isMatchBlocked(
            EventDocument event,
            RadarRuleDocument radar,
            RadarMatchPayload match,
            DynamicRulesSnapshot rules
    ) {
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                rules, event.title(), event.summaryLead(), radar.name())) {
            return true;
        }
        if (match.matchedTerms() != null) {
            for (String term : match.matchedTerms()) {
                if (BuiltInSensitiveWordGuard.hasHardBlockSignal(term, rules)) {
                    return true;
                }
            }
        }
        return false;
    }

    private String formatExternalNotification(
            String alertPrefix,
            String alertReason,
            String safeRadarName,
            String safeTitle,
            String safeSummaryLead,
            List<String> safeMatchedTerms,
            EventDocument event,
            RadarMatchPayload match
    ) {
        String eventUrl = properties.webBaseUrl() + "/events/" + event.eventId();
        String terms = !safeMatchedTerms.isEmpty()
                ? String.join("、", safeMatchedTerms)
                : "语义关联";
        String cleanSummary = EditorialTextUtils.stripInlineCitations(safeSummaryLead);
        StringBuilder sb = new StringBuilder();
        if ("【进展更新】".equals(alertPrefix) || "【热度异动】".equals(alertPrefix)) {
            sb.append(alertPrefix).append("PulseHub 脉络智汇\n");
        } else {
            sb.append("【PulseHub 脉络智汇 · 追踪进展】\n");
        }
        if (!isBlank(alertReason)) {
            sb.append("提醒原因：").append(alertReason).append("\n");
        }
        sb.append("关注雷达：").append(safeRadarName).append("\n");
        sb.append("最新事件：").append(safeTitle).append("\n");
        if (!isBlank(cleanSummary)) {
            sb.append("摘要：").append(cleanSummary).append("\n");
        }
        sb.append("关联线索：").append(terms)
                .append("（相关度 ").append(Math.round(match.matchScore() * 100)).append("%）\n");
        sb.append("查看完整脉络：").append(eventUrl);
        return sb.toString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
