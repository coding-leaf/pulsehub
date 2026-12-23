package com.pulsehub.api.notification;

import com.pulsehub.api.api.dto.ChannelTestResponse;
import com.pulsehub.api.api.dto.NotificationChannelCreateRequest;
import com.pulsehub.api.api.dto.NotificationChannelPatchRequest;
import com.pulsehub.api.api.dto.NotificationChannelResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.SecretBox;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Manages per-user notification channels with AES-256-GCM encryption, SSRF validation,
 * delivery policy validation, and quota-guarded live test delivery.
 */
@Service
public class NotificationChannelService {

    private static final Set<String> CREATABLE_TYPES = Set.of("feishu", "dingtalk", "wecom", "email");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern HH_MM_PATTERN = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");
    private static final int MIN_DAILY_PUSH_LIMIT = 1;
    private static final int MAX_DAILY_PUSH_LIMIT = 200;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final NotificationChannelRepository channelRepository;
    private final SecretBox secretBox;
    private final WebhookUrlValidator webhookUrlValidator;
    private final ExternalNotificationDispatcher dispatcher;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final PulseHubProperties properties;

    public NotificationChannelService(
            NotificationChannelRepository channelRepository,
            SecretBox secretBox,
            WebhookUrlValidator webhookUrlValidator,
            WebhookClient webhookClient,
            MailSender mailSender,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties
    ) {
        this.channelRepository = channelRepository;
        this.secretBox = secretBox;
        this.webhookUrlValidator = webhookUrlValidator;
        this.dispatcher = new ExternalNotificationDispatcher(secretBox, mailSender, webhookClient);
        this.quotaService = quotaService;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    public static String generateHexToken(int numBytes) {
        byte[] bytes = new byte[numBytes];
        SECURE_RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static void ensureDefaultInAppChannel(
            NotificationChannelRepository channelRepository,
            UserDocument user,
            Instant now
    ) {
        if (channelRepository.existsByUserIdAndChannelType(user.userId(), "in_app")) {
            return;
        }
        channelRepository.save(new NotificationChannelDocument(
                null,
                "nch_" + generateHexToken(12),
                user.userId(),
                user.workspaceId(),
                "in_app",
                "站内消息中心",
                "站内消息中心",
                null,
                true,
                true,
                now,
                now,
                NotificationChannelDocument.CURRENT_SCHEMA_VERSION
        ));
    }

    public List<NotificationChannelResponse> listChannels(String userId) {
        return channelRepository.findByUserIdOrderByCreatedAtAsc(userId).stream()
                .map(NotificationChannelService::toResponse)
                .toList();
    }

    public NotificationChannelResponse createChannel(String userId, NotificationChannelCreateRequest request) {
        rateLimiter.checkAllowed(RateLimitPolicies.CHANNEL_CREATE, userId);

        String channelType = normalizeChannelType(request.channelType());
        if (!CREATABLE_TYPES.contains(channelType)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "channel_type must be one of feishu, dingtalk, wecom, email"
            );
        }

        String rawTarget = validateTarget(channelType, request.target());
        String label = resolveLabel(request.label(), channelType);
        boolean enabled = request.enabled() == null || request.enabled();

        String defaultPushMode = "email".equals(channelType)
                ? NotificationChannelDocument.PUSH_MODE_DIGEST_ONLY
                : NotificationChannelDocument.PUSH_MODE_REALTIME;
        String pushMode = validatePushMode(request.pushMode(), defaultPushMode);
        String digestFrequency = validateDigestFrequency(
                request.digestFrequency(), NotificationChannelDocument.DIGEST_FREQ_DAILY
        );
        String digestTime = validateTime(
                request.digestTime(), NotificationChannelDocument.DEFAULT_DIGEST_TIME, "digest_time"
        );
        Integer dailyPushLimit = validateDailyPushLimit(request.dailyPushLimit());
        boolean quietHoursEnabled = Boolean.TRUE.equals(request.quietHoursEnabled());
        String quietStart = validateTime(
                request.quietStart(), NotificationChannelDocument.DEFAULT_QUIET_START, "quiet_start"
        );
        String quietEnd = validateTime(
                request.quietEnd(), NotificationChannelDocument.DEFAULT_QUIET_END, "quiet_end"
        );
        validateQuietWindow(quietHoursEnabled, quietStart, quietEnd);

        Instant now = Instant.now();

        NotificationChannelDocument doc = new NotificationChannelDocument(
                null,
                "nch_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                userId,
                userId,
                channelType,
                label,
                SecretBox.maskTarget(channelType, rawTarget),
                secretBox.encrypt(rawTarget),
                enabled,
                false,
                now,
                now,
                NotificationChannelDocument.CURRENT_SCHEMA_VERSION,
                pushMode,
                digestFrequency,
                digestTime,
                null,
                dailyPushLimit,
                quietHoursEnabled,
                quietStart,
                quietEnd
        );
        return toResponse(channelRepository.save(doc));
    }

    public NotificationChannelResponse updateChannel(
            String userId,
            String channelConfigId,
            NotificationChannelPatchRequest request
    ) {
        NotificationChannelDocument existing = channelRepository
                .findByChannelConfigIdAndUserId(channelConfigId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "notification channel not found"));

        String label = (request.label() != null && !request.label().isBlank())
                ? request.label().trim()
                : existing.label();
        boolean enabled = request.enabled() != null ? request.enabled() : existing.enabled();
        String targetMasked = existing.targetMasked();
        String targetEncrypted = existing.targetEncrypted();
        boolean verified = existing.verified();

        if (request.target() != null && !request.target().isBlank()) {
            if ("in_app".equals(existing.channelType()) || "rss".equals(existing.channelType())) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "cannot modify target of built-in channel");
            }
            String validated = validateTarget(existing.channelType(), request.target());
            targetMasked = SecretBox.maskTarget(existing.channelType(), validated);
            targetEncrypted = secretBox.encrypt(validated);
            verified = false;
        }

        String pushMode = request.pushMode() != null
                ? validatePushMode(request.pushMode(), existing.effectivePushMode())
                : existing.effectivePushMode();
        String digestFrequency = request.digestFrequency() != null
                ? validateDigestFrequency(request.digestFrequency(), existing.effectiveDigestFrequency())
                : existing.effectiveDigestFrequency();
        String digestTime = request.digestTime() != null
                ? validateTime(request.digestTime(), existing.effectiveDigestTime(), "digest_time")
                : existing.effectiveDigestTime();

        Integer dailyPushLimit;
        if (Boolean.TRUE.equals(request.clearDailyPushLimit())) {
            dailyPushLimit = null;
        } else if (request.dailyPushLimit() != null) {
            dailyPushLimit = validateDailyPushLimit(request.dailyPushLimit());
        } else {
            dailyPushLimit = existing.dailyPushLimit();
        }

        boolean quietHoursEnabled = request.quietHoursEnabled() != null
                ? request.quietHoursEnabled()
                : existing.effectiveQuietHoursEnabled();
        String quietStart = request.quietStart() != null
                ? validateTime(request.quietStart(), existing.effectiveQuietStart(), "quiet_start")
                : existing.effectiveQuietStart();
        String quietEnd = request.quietEnd() != null
                ? validateTime(request.quietEnd(), existing.effectiveQuietEnd(), "quiet_end")
                : existing.effectiveQuietEnd();
        validateQuietWindow(quietHoursEnabled, quietStart, quietEnd);

        NotificationChannelDocument updated = new NotificationChannelDocument(
                existing.id(),
                existing.channelConfigId(),
                existing.userId(),
                existing.workspaceId(),
                existing.channelType(),
                label,
                targetMasked,
                targetEncrypted,
                enabled,
                verified,
                existing.createdAt(),
                Instant.now(),
                NotificationChannelDocument.CURRENT_SCHEMA_VERSION,
                pushMode,
                digestFrequency,
                digestTime,
                existing.lastDigestSentDay(),
                dailyPushLimit,
                quietHoursEnabled,
                quietStart,
                quietEnd
        );
        return toResponse(channelRepository.save(updated));
    }

    public void deleteChannel(String userId, String channelConfigId) {
        NotificationChannelDocument existing = channelRepository
                .findByChannelConfigIdAndUserId(channelConfigId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "notification channel not found"));
        if ("in_app".equals(existing.channelType())) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "built-in in_app channel cannot be deleted");
        }
        channelRepository.delete(existing);
    }

    public ChannelTestResponse testChannel(AuthenticatedUser user, String channelConfigId) {
        rateLimiter.checkAllowed(RateLimitPolicies.CHANNEL_TEST, user.userId());

        NotificationChannelDocument channel = channelRepository
                .findByChannelConfigIdAndUserId(channelConfigId, user.userId())
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "notification channel not found"));

        if ("in_app".equals(channel.channelType())) {
            return new ChannelTestResponse(channel.channelConfigId(), channel.channelType(), true, "站内消息中心通道正常");
        }

        quotaService.consume(user.userId(), user.planTier(), QuotaMetric.WEBHOOK_PUSHES);
        String testText = "【PulseHub 脉络智汇】推送渠道已连接成功！后续您关注的主题雷达有新进展时，提醒将发送到此处。\n前往 PulseHub："
                + properties.webBaseUrl();
        ExternalNotificationDispatcher.DispatchResult result = dispatcher.dispatch(
                channel,
                "【PulseHub 脉络智汇】推送渠道测试邮件",
                testText,
                "渠道凭据解密失败，请重新保存渠道配置",
                "渠道目标配置缺失"
        );
        boolean delivered = result.delivered();
        String detail = delivered ? ("email".equals(channel.channelType()) ? "测试邮件已发送" : "推送测试成功") : result.errorMessage();

        if (delivered && !channel.verified()) {
            channelRepository.save(new NotificationChannelDocument(
                    channel.id(),
                    channel.channelConfigId(),
                    channel.userId(),
                    channel.workspaceId(),
                    channel.channelType(),
                    channel.label(),
                    channel.targetMasked(),
                    channel.targetEncrypted(),
                    channel.enabled(),
                    true,
                    channel.createdAt(),
                    Instant.now(),
                    NotificationChannelDocument.CURRENT_SCHEMA_VERSION,
                    channel.pushMode(),
                    channel.digestFrequency(),
                    channel.digestTime(),
                    channel.lastDigestSentDay(),
                    channel.dailyPushLimit(),
                    channel.quietHoursEnabled(),
                    channel.quietStart(),
                    channel.quietEnd()
            ));
        }

        return new ChannelTestResponse(channel.channelConfigId(), channel.channelType(), delivered, detail);
    }

    private String validateTarget(String channelType, String rawTarget) {
        String trimmed = rawTarget == null ? "" : rawTarget.trim();
        if ("email".equals(channelType)) {
            if (!EMAIL_PATTERN.matcher(trimmed).matches()) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid email target");
            }
            return trimmed.toLowerCase(Locale.ROOT);
        }
        webhookUrlValidator.validate(channelType, trimmed);
        return trimmed;
    }

    private static String normalizeChannelType(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String validatePushMode(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!NotificationChannelDocument.VALID_PUSH_MODES.contains(normalized)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "push_mode must be realtime or digest_only");
        }
        return normalized;
    }

    private static String validateDigestFrequency(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!NotificationChannelDocument.VALID_DIGEST_FREQUENCIES.contains(normalized)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "digest_frequency must be daily, weekdays, or weekly_monday"
            );
        }
        return normalized;
    }

    private static String validateTime(String raw, String fallback, String fieldName) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (!HH_MM_PATTERN.matcher(trimmed).matches()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, fieldName + " must be HH:mm (00:00-23:59)");
        }
        return trimmed;
    }

    private static Integer validateDailyPushLimit(Integer value) {
        if (value == null) {
            return null;
        }
        if (value < MIN_DAILY_PUSH_LIMIT || value > MAX_DAILY_PUSH_LIMIT) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "daily_push_limit must be between " + MIN_DAILY_PUSH_LIMIT + " and " + MAX_DAILY_PUSH_LIMIT
            );
        }
        return value;
    }

    private static void validateQuietWindow(boolean enabled, String start, String end) {
        if (enabled && start.equals(end)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "quiet_start and quiet_end cannot be identical when quiet hours are enabled"
            );
        }
    }

    private static String resolveLabel(String rawLabel, String channelType) {
        if (rawLabel != null && !rawLabel.isBlank()) {
            return rawLabel.trim();
        }
        return switch (channelType) {
            case "feishu" -> "飞书机器人";
            case "dingtalk" -> "钉钉机器人";
            case "wecom" -> "企业微信机器人";
            case "email" -> "邮件通知";
            default -> channelType;
        };
    }

    public static NotificationChannelResponse toResponse(NotificationChannelDocument doc) {
        return new NotificationChannelResponse(
                doc.channelConfigId(),
                doc.channelType(),
                doc.label(),
                doc.targetMasked(),
                doc.enabled(),
                doc.verified(),
                doc.createdAt(),
                doc.effectivePushMode(),
                doc.effectiveDigestFrequency(),
                doc.effectiveDigestTime(),
                doc.dailyPushLimit(),
                doc.effectiveQuietHoursEnabled(),
                doc.effectiveQuietStart(),
                doc.effectiveQuietEnd()
        );
    }
}
