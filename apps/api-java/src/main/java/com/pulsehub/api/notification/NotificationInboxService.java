package com.pulsehub.api.notification;

import com.pulsehub.api.api.dto.NotificationItemResponse;
import com.pulsehub.api.api.dto.NotificationPageResponse;
import com.pulsehub.api.api.dto.NotificationQuery;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.security.SecretBox;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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

    private final MongoTemplate mongoTemplate;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final NotificationChannelRepository channelRepository;
    private final SecretBox secretBox;
    private final MailSender mailSender;
    private final WebhookClient webhookClient;
    private final SlidingWindowRateLimiter rateLimiter;
    private final PulseHubProperties properties;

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
        this.mongoTemplate = mongoTemplate;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.channelRepository = channelRepository;
        this.secretBox = secretBox;
        this.mailSender = mailSender;
        this.webhookClient = webhookClient;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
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

        List<NotificationItemResponse> items = mongoTemplate.find(pageQuery, DeliveryLogDocument.class).stream()
                .map(NotificationInboxService::toItemResponse)
                .toList();

        return new NotificationPageResponse(query.page(), query.pageSize(), total, unreadCount, items);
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

        // Fail-Closed: re-verify event safety_status == "passed" before resending.
        EventDocument passedEvent = null;
        if (claimed.eventId() != null && !claimed.eventId().isBlank()) {
            Optional<EventDocument> eventOpt = eventRepository
                    .findByEventIdAndSafetyStatus(claimed.eventId(), SafetyStatus.PASSED.getValue())
                    .filter(e -> SafetyStatus.isPassed(e.safetyStatus()));
            if (eventOpt.isEmpty()) {
                updateRetryOutcome(deliveryId, "skipped", "事件已下线或未通过安全校验", null);
                throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
            }
            passedEvent = eventOpt.get();
        }

        Optional<NotificationChannelDocument> channelOpt = resolveEnabledChannel(userId, claimed);
        if (channelOpt.isEmpty()) {
            updateRetryOutcome(deliveryId, "failed", "对应外部通知渠道已停用或已删除", null);
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "对应外部通知渠道已停用或已删除");
        }
        NotificationChannelDocument channel = channelOpt.get();

        String rawTarget = secretBox.decrypt(channel.targetEncrypted());
        if (rawTarget == null || rawTarget.isBlank()) {
            DeliveryLogDocument failedDoc = updateRetryOutcome(deliveryId, "failed", "通知渠道目标配置无效", null);
            return toItemResponse(failedDoc != null ? failedDoc : claimed);
        }

        String messageText = buildRetryMessage(claimed, passedEvent);
        boolean delivered;
        String errorMessage = null;
        if ("email".equals(channel.channelType())) {
            String subject = passedEvent != null
                    ? "【PulseHub 追踪进展】" + claimed.radarName() + "：" + passedEvent.title()
                    : "【PulseHub 每日追踪简报】" + claimed.radarName();
            MailSender.MailSendResult result = mailSender.send(new MailSender.MailMessage(
                    rawTarget,
                    subject,
                    messageText
            ));
            delivered = result.delivered();
            if (!delivered) {
                errorMessage = (result.detail() != null && !result.detail().isBlank())
                        ? result.detail()
                        : "邮件推送失败，请稍后重试";
            }
        } else {
            WebhookClient.WebhookSendResult result = webhookClient.sendText(
                    new WebhookClient.WebhookSendCommand(channel.channelType(), rawTarget, messageText)
            );
            delivered = result.delivered();
            if (!delivered) {
                errorMessage = (result.message() != null && !result.message().isBlank())
                        ? result.message()
                        : "Webhook 推送失败，请检查配置后重试";
            }
        }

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
        if (!last.isBlank() && (channelType == null || channelType.equals(prev) || last.startsWith("chn_"))) {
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
        String title = event != null ? event.title() : doc.eventTitle();
        String summaryLead = event != null ? event.summaryLead() : doc.eventSummaryLead();
        String cleanSummary = EditorialTextUtils.stripInlineCitations(summaryLead);
        String eventUrl = (doc.eventId() != null && !doc.eventId().isBlank())
                ? properties.webBaseUrl() + "/events/" + doc.eventId()
                : properties.webBaseUrl() + "/radars";
        StringBuilder sb = new StringBuilder();
        sb.append("【PulseHub 脉络智汇 · 追踪通知】\n");
        sb.append("关注雷达：").append(doc.radarName()).append("\n");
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

    private static NotificationItemResponse toItemResponse(DeliveryLogDocument doc) {
        return new NotificationItemResponse(
                doc.deliveryId(),
                doc.radarId(),
                doc.radarName(),
                doc.eventId(),
                doc.eventTitle(),
                doc.eventSummaryLead(),
                doc.channelKey(),
                doc.channelType() != null ? doc.channelType() : "in_app",
                doc.matchScore(),
                doc.matchedTerms() != null ? doc.matchedTerms() : List.of(),
                doc.status(),
                doc.attemptCount(),
                doc.errorMessage(),
                doc.readAt() != null,
                doc.readAt(),
                doc.createdAt()
        );
    }
}
