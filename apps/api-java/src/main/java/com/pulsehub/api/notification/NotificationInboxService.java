package com.pulsehub.api.notification;

import com.pulsehub.api.api.dto.NotificationItemResponse;
import com.pulsehub.api.api.dto.NotificationPageResponse;
import com.pulsehub.api.api.dto.NotificationQuery;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.IntelReportDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.IntelReportRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.security.SecretBox;
import com.pulsehub.api.service.ComplianceLexiconService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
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
 * Queries and updates in-app radar match notifications and retries failed external deliveries
 * stored in {@code delivery_logs}.
 */
@Service
public class NotificationInboxService {

    private static final int MAX_RETRY_ATTEMPTS = 3;
    private static final Set<String> REPORT_ALERT_TYPES = Set.of("report_ready", "report_failed");

    private final MongoTemplate mongoTemplate;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final IntelReportRepository intelReportRepository;
    private final NotificationChannelRepository channelRepository;
    private final ExternalNotificationDispatcher dispatcher;
    private final SlidingWindowRateLimiter rateLimiter;
    private final PulseHubProperties properties;
    private final ComplianceLexiconService complianceLexiconService;

    @Autowired
    public NotificationInboxService(
            MongoTemplate mongoTemplate,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider,
            ObjectProvider<IntelReportRepository> intelReportRepositoryProvider
    ) {
        this(
                mongoTemplate,
                deliveryLogRepository,
                eventRepository,
                channelRepository,
                secretBox,
                mailSender,
                webhookClient,
                rateLimiter,
                properties,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                intelReportRepositoryProvider != null ? intelReportRepositoryProvider.getIfAvailable() : null
        );
    }

    public NotificationInboxService(
            MongoTemplate mongoTemplate,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties
    ) {
        this(
                mongoTemplate,
                deliveryLogRepository,
                eventRepository,
                channelRepository,
                secretBox,
                mailSender,
                webhookClient,
                rateLimiter,
                properties,
                (ComplianceLexiconService) null,
                (IntelReportRepository) null
        );
    }

    public NotificationInboxService(
            MongoTemplate mongoTemplate,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties,
            ComplianceLexiconService complianceLexiconService
    ) {
        this(
                mongoTemplate,
                deliveryLogRepository,
                eventRepository,
                channelRepository,
                secretBox,
                mailSender,
                webhookClient,
                rateLimiter,
                properties,
                complianceLexiconService,
                (IntelReportRepository) null
        );
    }

    public NotificationInboxService(
            MongoTemplate mongoTemplate,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            NotificationChannelRepository channelRepository,
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties,
            ComplianceLexiconService complianceLexiconService,
            IntelReportRepository intelReportRepository
    ) {
        this.mongoTemplate = mongoTemplate;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.intelReportRepository = intelReportRepository;
        this.channelRepository = channelRepository;
        this.dispatcher = new ExternalNotificationDispatcher(secretBox, mailSender, webhookClient);
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.complianceLexiconService = complianceLexiconService;
    }

    public NotificationPageResponse listNotifications(NotificationQuery query) {
        Criteria criteria = buildInboxCriteria(query);
        long total = mongoTemplate.count(Query.query(criteria), DeliveryLogDocument.class);
        long unreadCount = deliveryLogRepository.countByUserIdAndChannelTypeAndReadAtIsNull(query.userId(), "in_app");

        if (total == 0L) {
            return new NotificationPageResponse(query.page(), query.pageSize(), 0L, unreadCount, List.of());
        }

        long offset = (long) (query.page() - 1) * query.pageSize();
        Query pageQuery = Query.query(criteria)
                .with(Sort.by(Sort.Order.desc("created_at")))
                .skip(offset)
                .limit(query.pageSize());

        List<DeliveryLogDocument> rawLogs = mongoTemplate.find(pageQuery, DeliveryLogDocument.class);
        if (rawLogs == null || rawLogs.isEmpty()) {
            return new NotificationPageResponse(query.page(), query.pageSize(), total, unreadCount, List.of());
        }

        // Fail-Closed: separate async report notifications from event notifications.
        Set<String> eventIds = new LinkedHashSet<>();
        Set<String> reportIds = new LinkedHashSet<>();
        for (DeliveryLogDocument doc : rawLogs) {
            if (doc.eventId() == null || doc.eventId().isBlank()) {
                continue;
            }
            if (isReportAlert(doc)) {
                reportIds.add(doc.eventId());
            } else {
                eventIds.add(doc.eventId());
            }
        }

        Map<String, EventDocument> passedEventsById = eventIds.isEmpty()
                ? Map.of()
                : eventRepository.findByEventIdInAndSafetyStatus(eventIds, SafetyStatus.PASSED.getValue())
                        .stream()
                        .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                        .collect(Collectors.toMap(EventDocument::eventId, Function.identity(), (a, b) -> a));

        Set<String> ownedReportIds = (intelReportRepository == null || reportIds.isEmpty())
                ? Set.of()
                : intelReportRepository.findByReportIdInAndUserId(reportIds, query.userId())
                        .stream()
                        .map(IntelReportDocument::reportId)
                        .collect(Collectors.toSet());

        DynamicRulesSnapshot rules = dynamicRules();
        List<NotificationItemResponse> items = new ArrayList<>();
        int excludedCount = 0;
        for (DeliveryLogDocument doc : rawLogs) {
            if (isReportAlert(doc)) {
                boolean missingReportId = doc.eventId() == null || doc.eventId().isBlank();
                boolean ownershipMissing = intelReportRepository != null && !ownedReportIds.contains(doc.eventId());
                if (missingReportId || ownershipMissing || isBlockedDeliveryFields(doc, rules)) {
                    excludedCount++;
                    continue;
                }
                items.add(toItemResponse(doc));
                continue;
            }
            EventDocument event = doc.eventId() != null ? passedEventsById.get(doc.eventId()) : null;
            if (event == null || isBlockedNotification(doc, event, rules)) {
                excludedCount++;
                continue;
            }
            items.add(toItemResponse(doc));
        }

        long adjustedTotal = Math.max(items.size(), total - excludedCount);
        long adjustedUnread = Math.max(0L, unreadCount - Math.min(unreadCount, excludedCount));
        return new NotificationPageResponse(query.page(), query.pageSize(), adjustedTotal, adjustedUnread, items);
    }

    public void markRead(String userId, String deliveryId) {
        DeliveryLogDocument doc = deliveryLogRepository.findByDeliveryIdAndUserId(deliveryId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "notification not found"));
        if (doc.readAt() != null) {
            return;
        }
        mongoTemplate.updateFirst(
                Query.query(Criteria.where("delivery_id").is(deliveryId).and("user_id").is(userId)),
                new Update().set("read_at", Instant.now()),
                DeliveryLogDocument.class
        );
    }

    public void markAllRead(String userId) {
        mongoTemplate.updateMulti(
                Query.query(Criteria.where("user_id").is(userId)
                        .and("channel_type").is("in_app")
                        .and("read_at").is(null)),
                new Update().set("read_at", Instant.now()),
                DeliveryLogDocument.class
        );
    }

    public NotificationItemResponse retryFailedDelivery(String userId, String deliveryId) {
        rateLimiter.checkAllowed(RateLimitPolicies.NOTIFICATION_RETRY, userId);

        DeliveryLogDocument existing = deliveryLogRepository.findByDeliveryIdAndUserId(deliveryId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "notification not found"));
        if ("in_app".equals(existing.channelType())) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "站内通知无需重新发送");
        }
        if (!"failed".equals(existing.status())) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "仅支持重试推送失败的外部通知");
        }
        if (existing.attemptCount() >= MAX_RETRY_ATTEMPTS) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "已达到最大重试次数（3次）");
        }

        Query casQuery = Query.query(Criteria.where("delivery_id").is(deliveryId)
                .and("user_id").is(userId)
                .and("channel_type").ne("in_app")
                .and("status").is("failed")
                .and("attempt_count").lt(MAX_RETRY_ATTEMPTS));
        Update casUpdate = new Update()
                .set("status", "retrying")
                .inc("attempt_count", 1);

        DeliveryLogDocument claimed = mongoTemplate.findAndModify(
                casQuery,
                casUpdate,
                FindAndModifyOptions.options().returnNew(true),
                DeliveryLogDocument.class
        );
        if (claimed == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "通知状态已变更，请刷新后重试");
        }

        // Fail-Closed: re-verify event safety_status == "passed" and sensitive guard before resending.
        DynamicRulesSnapshot rules = dynamicRules();
        EventDocument passedEvent = null;
        if (claimed.eventId() != null && !claimed.eventId().isBlank()) {
            Optional<EventDocument> eventOpt = eventRepository
                    .findByEventIdAndSafetyStatus(claimed.eventId(), SafetyStatus.PASSED.getValue())
                    .filter(e -> SafetyStatus.isPassed(e.safetyStatus()));
            if (eventOpt.isEmpty() || isBlockedNotification(claimed, eventOpt.get(), rules)) {
                updateRetryOutcome(deliveryId, "skipped", "事件已下线或未通过安全校验", null);
                throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
            }
            passedEvent = eventOpt.get();
        } else if (isBlockedDeliveryFields(claimed, rules)) {
            updateRetryOutcome(deliveryId, "skipped", "内容未通过安全校验", null);
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

        Optional<NotificationChannelDocument> channelOpt = resolveEnabledChannel(userId, claimed);
        if (channelOpt.isEmpty()) {
            updateRetryOutcome(deliveryId, "failed", "对应外部通知渠道已停用或已删除", null);
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "对应外部通知渠道已停用或已删除");
        }
        NotificationChannelDocument channel = channelOpt.get();

        String safeRadarName = BuiltInSensitiveWordGuard.sanitizeLeaderNames(claimed.radarName());
        String messageText = buildRetryMessage(claimed, passedEvent);
        String subject = passedEvent != null
                ? "【PulseHub 追踪进展】" + safeRadarName + "："
                        + BuiltInSensitiveWordGuard.sanitizeLeaderNames(passedEvent.title())
                : "【PulseHub 每日追踪简报】" + safeRadarName;
        ExternalNotificationDispatcher.DispatchResult result = dispatcher.dispatch(
                channel,
                subject,
                messageText,
                "通知渠道凭据解密失败，请重新配置",
                "通知渠道目标配置无效"
        );
        boolean delivered = result.delivered();
        String errorMessage = delivered
                ? null
                : (result.errorMessage() != null && !result.errorMessage().isBlank())
                        ? result.errorMessage()
                        : ("email".equals(channel.channelType()) ? "邮件推送失败，请稍后重试" : "Webhook 推送失败，请检查配置后重试");

        DeliveryLogDocument finalDoc = updateRetryOutcome(
                deliveryId,
                delivered ? "sent" : "failed",
                delivered ? null : errorMessage,
                delivered ? Instant.now() : null
        );
        return toItemResponse(finalDoc != null ? finalDoc : claimed);
    }

    private Optional<NotificationChannelDocument> resolveEnabledChannel(
            String userId,
            DeliveryLogDocument doc
    ) {
        String configId = doc.channelConfigId();
        if (configId == null || configId.isBlank()) {
            configId = extractChannelConfigIdFromIdempotencyKey(doc.idempotencyKey(), doc.channelType());
        }
        if (configId != null && !configId.isBlank()) {
            Optional<NotificationChannelDocument> byId = channelRepository
                    .findByChannelConfigIdAndUserId(configId, userId)
                    .filter(NotificationChannelDocument::enabled);
            if (byId.isPresent()) {
                return byId;
            }
        }
        return channelRepository.findByUserIdAndEnabledTrueOrderByCreatedAtAsc(userId).stream()
                .filter(c -> doc.channelType() != null && doc.channelType().equals(c.channelType()))
                .findFirst();
    }

    static String extractChannelConfigIdFromIdempotencyKey(String idempotencyKey, String channelType) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        String[] parts = idempotencyKey.split(":");
        if (parts.length < 2) {
            return null;
        }
        String last = parts[parts.length - 1];
        String prev = parts[parts.length - 2];
        if (!last.isBlank() && (channelType == null || channelType.equals(prev)
                || last.startsWith("nch_") || last.startsWith("chn_"))) {
            return last;
        }
        return null;
    }

    private DeliveryLogDocument updateRetryOutcome(
            String deliveryId,
            String status,
            String errorMessage,
            Instant sentAt
    ) {
        Update update = new Update()
                .set("status", status)
                .set("error_message", errorMessage);
        if (sentAt != null) {
            update.set("sent_at", sentAt);
        }
        return mongoTemplate.findAndModify(
                Query.query(Criteria.where("delivery_id").is(deliveryId)),
                update,
                FindAndModifyOptions.options().returnNew(true),
                DeliveryLogDocument.class
        );
    }

    private String buildRetryMessage(DeliveryLogDocument doc, EventDocument event) {
        String title = BuiltInSensitiveWordGuard.sanitizeLeaderNames(event != null ? event.title() : doc.eventTitle());
        String summaryLead = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                event != null ? event.summaryLead() : doc.eventSummaryLead());
        String cleanSummary = EditorialTextUtils.stripInlineCitations(summaryLead);
        String eventUrl = (doc.eventId() != null && !doc.eventId().isBlank())
                ? properties.webBaseUrl() + "/events/" + doc.eventId()
                : properties.webBaseUrl() + "/radars";
        StringBuilder sb = new StringBuilder();
        sb.append("【PulseHub 脉络智汇 · 追踪通知】\n");
        sb.append("关注雷达：").append(BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.radarName())).append("\n");
        if (title != null && !title.isBlank()) {
            sb.append("动态标题：").append(title).append("\n");
        }
        if (cleanSummary != null && !cleanSummary.isBlank()) {
            sb.append("摘要：").append(cleanSummary).append("\n");
        }
        sb.append("查看详情：").append(eventUrl);
        return sb.toString();
    }

    private static Criteria buildInboxCriteria(NotificationQuery query) {
        List<Criteria> parts = new ArrayList<>();
        parts.add(Criteria.where("user_id").is(query.userId()));
        if ("in_app".equals(query.channelScope())) {
            parts.add(Criteria.where("channel_type").is("in_app"));
        } else if ("external".equals(query.channelScope())) {
            parts.add(Criteria.where("channel_type").ne("in_app"));
        }
        if (query.status() != null) {
            parts.add(Criteria.where("status").is(query.status()));
        }
        if (query.unreadOnly()) {
            parts.add(Criteria.where("read_at").is(null));
        }
        if (query.radarId() != null) {
            parts.add(Criteria.where("radar_id").is(query.radarId()));
        }
        return new Criteria().andOperator(parts.toArray(Criteria[]::new));
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private static boolean isReportAlert(DeliveryLogDocument doc) {
        return REPORT_ALERT_TYPES.contains(doc.effectiveAlertType());
    }

    private static boolean isBlockedNotification(
            DeliveryLogDocument doc,
            EventDocument event,
            DynamicRulesSnapshot rules
    ) {
        if (isBlockedDeliveryFields(doc, rules)) {
            return true;
        }
        if (event != null && BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                rules, event.title(), event.summaryLead())) {
            return true;
        }
        return false;
    }

    private static boolean isBlockedDeliveryFields(DeliveryLogDocument doc, DynamicRulesSnapshot rules) {
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                rules, doc.eventTitle(), doc.eventSummaryLead(), doc.radarName())) {
            return true;
        }
        if (doc.matchedTerms() != null) {
            for (String term : doc.matchedTerms()) {
                if (BuiltInSensitiveWordGuard.hasHardBlockSignal(term, rules)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static NotificationItemResponse toItemResponse(DeliveryLogDocument doc) {
        List<String> sanitizedTerms = doc.matchedTerms() == null
                ? List.of()
                : doc.matchedTerms().stream()
                        .map(BuiltInSensitiveWordGuard::sanitizeLeaderNames)
                        .toList();
        return new NotificationItemResponse(
                doc.deliveryId(),
                doc.radarId(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.radarName()),
                doc.eventId(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.eventTitle()),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.eventSummaryLead()),
                doc.channelKey(),
                doc.channelType() != null ? doc.channelType() : "in_app",
                doc.matchScore(),
                sanitizedTerms,
                doc.status(),
                doc.attemptCount(),
                doc.errorMessage(),
                doc.readAt() != null,
                doc.readAt(),
                doc.createdAt(),
                doc.effectiveAlertType(),
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.alertReason())
        );
    }
}
