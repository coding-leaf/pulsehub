package com.pulsehub.api.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Processes {@code pulse:radar_matches} events with Fail-Closed safety verification,
 * atomic quota enforcement, and per-channel {@code uk_idempotency_key} deduplication.
 */
@Service
public class RadarMatchDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(RadarMatchDeliveryService.class);

    private final ObjectMapper objectMapper;
    private final EventRepository eventRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final UserRepository userRepository;
    private final NotificationChannelRepository channelRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final MongoTemplate mongoTemplate;
    private final QuotaService quotaService;
    private final SecretBox secretBox;
    private final WebhookClient webhookClient;
    private final MailSender mailSender;
    private final PulseHubProperties properties;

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
        this.objectMapper = objectMapper;
        this.eventRepository = eventRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.userRepository = userRepository;
        this.channelRepository = channelRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.mongoTemplate = mongoTemplate;
        this.quotaService = quotaService;
        this.secretBox = secretBox;
        this.webhookClient = webhookClient;
        this.mailSender = mailSender;
        this.properties = properties;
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
        List<NotificationChannelDocument> pendingChannels = channels.stream()
                .filter(channel -> !deliveryLogRepository.existsByIdempotencyKey(
                        buildDeliveryKey(matchKey, channel)))
                .toList();
        if (pendingChannels.isEmpty()) {
            log.debug("All enabled channels already delivered for match_key={}", matchKey);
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
        Instant now = Instant.now();

        DeliveryLogDocument initial = new DeliveryLogDocument(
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
                channel.channelType(),
                channel.channelConfigId(),
                match.matchScore(),
                match.matchedTerms() != null ? match.matchedTerms() : List.of(),
                isInApp ? "sent" : "queued",
                null,
                isInApp ? 1 : 0,
                null,
                isInApp ? now : null,
                now,
                "0.8"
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

        try {
            quotaService.consume(user.userId(), user.planTier(), QuotaMetric.WEBHOOK_PUSHES);
        } catch (PulseHubException ex) {
            if (ex.getErrorCode() == ErrorCode.QUOTA_EXCEEDED) {
                updateDeliveryStatus(saved.deliveryId(), "skipped", 0, "webhook_pushes quota exceeded", null);
                return;
            }
            throw ex;
        }

        String rawTarget = secretBox.decrypt(channel.targetEncrypted());
        if (isBlank(rawTarget)) {
            updateDeliveryStatus(saved.deliveryId(), "failed", 1, "missing encrypted target", null);
            return;
        }

        String messageText = formatExternalNotification(radar, event, match);
        boolean delivered;
        String errorMessage = null;

        if ("email".equals(channel.channelType())) {
            MailSender.MailSendResult result = mailSender.send(new MailSender.MailMessage(
                    rawTarget,
                    "【PulseHub 追踪进展】" + radar.name() + "：" + event.title(),
                    messageText
            ));
            delivered = result.delivered();
            if (!delivered) {
                errorMessage = result.detail();
            }
        } else {
            WebhookClient.WebhookSendResult result = webhookClient.sendText(
                    new WebhookClient.WebhookSendCommand(channel.channelType(), rawTarget, messageText)
            );
            delivered = result.delivered();
            if (!delivered) {
                errorMessage = result.message();
            }
        }

        updateDeliveryStatus(
                saved.deliveryId(),
                delivered ? "sent" : "failed",
                1,
                errorMessage,
                delivered ? Instant.now() : null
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
                    Instant.now(),
                    "0.3"
            ));
        } catch (DuplicateKeyException ignored) {
            // Already recorded
        }
    }

    private void touchRadarLastMatched(String radarId) {
        mongoTemplate.updateFirst(
                Query.query(Criteria.where("radar_id").is(radarId)),
                new Update().set("last_matched_at", Instant.now()),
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

    private String formatExternalNotification(RadarRuleDocument radar, EventDocument event, RadarMatchPayload match) {
        String eventUrl = properties.webBaseUrl() + "/events/" + event.eventId();
        String terms = (match.matchedTerms() != null && !match.matchedTerms().isEmpty())
                ? String.join("、", match.matchedTerms())
                : "语义关联";
        String cleanSummary = EditorialTextUtils.stripInlineCitations(event.summaryLead());
        StringBuilder sb = new StringBuilder();
        sb.append("【PulseHub 脉络智汇 · 追踪进展】\n");
        sb.append("关注雷达：").append(radar.name()).append("\n");
        sb.append("最新事件：").append(event.title()).append("\n");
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
