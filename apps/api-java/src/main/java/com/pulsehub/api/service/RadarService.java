package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.RadarPatchRequest;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarUpsertRequest;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.messaging.RadarSyncPayload;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Manages personal topic radar rules and synchronizes changes to {@code pulse:radar_sync}.
 */
@Service
public class RadarService {

    private static final double DEFAULT_MIN_SCORE = 0.62;
    public static final String DEFAULT_DIGEST_SCHEDULE_TIME = "08:00";
    private static final Pattern DIGEST_TIME_PATTERN = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");

    private final RadarRuleRepository radarRuleRepository;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final RadarSyncPublisher radarSyncPublisher;
    private final ObjectMapper objectMapper;

    public RadarService(
            RadarRuleRepository radarRuleRepository,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            RadarSyncPublisher radarSyncPublisher,
            ObjectMapper objectMapper
    ) {
        this.radarRuleRepository = radarRuleRepository;
        this.quotaService = quotaService;
        this.rateLimiter = rateLimiter;
        this.radarSyncPublisher = radarSyncPublisher;
        this.objectMapper = objectMapper;
    }

    public RadarResponse createRadar(AuthenticatedUser user, RadarUpsertRequest request) {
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
        boolean scheduleEnabled = Boolean.TRUE.equals(request.digestScheduleEnabled());
        String scheduleTime = normalizeDigestScheduleTime(request.digestScheduleTime(), DEFAULT_DIGEST_SCHEDULE_TIME);
        RadarRuleDocument doc = new RadarRuleDocument(
                null,
                "rad_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                user.userId(),
                user.userId(),
                request.name().trim(),
                sanitizeList(request.keywords()),
                sanitizeList(request.entities()),
                request.semanticQuery() != null ? request.semanticQuery().trim() : "",
                sanitizeList(request.channelKeys()),
                null,
                request.minMatchScore() != null ? request.minMatchScore() : DEFAULT_MIN_SCORE,
                request.enabled() == null || request.enabled(),
                null,
                null,
                null,
                null,
                scheduleEnabled,
                scheduleTime,
                null,
                now,
                now,
                RadarRuleDocument.CURRENT_SCHEMA_VERSION
        );
        RadarRuleDocument saved = radarRuleRepository.save(doc);
        publishSyncEvent("radar.upserted", saved);
        return toResponse(saved);
    }

    public RadarResponse updateRadar(String userId, String radarId, RadarPatchRequest request) {
        RadarRuleDocument existing = radarRuleRepository.findByRadarIdAndUserId(radarId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "radar not found"));

        String name = (request.name() != null && !request.name().isBlank())
                ? request.name().trim()
                : existing.name();
        String semanticQuery = request.semanticQuery() != null
                ? request.semanticQuery().trim()
                : (existing.semanticQuery() != null ? existing.semanticQuery() : "");
        List<String> keywords = request.keywords() != null
                ? sanitizeList(request.keywords())
                : safeList(existing.keywords());
        List<String> entities = request.entities() != null
                ? sanitizeList(request.entities())
                : safeList(existing.entities());
        List<String> channelKeys = request.channelKeys() != null
                ? sanitizeList(request.channelKeys())
                : safeList(existing.channelKeys());
        double minScore = request.minMatchScore() != null
                ? request.minMatchScore()
                : existing.minMatchScore();
        boolean enabled = request.enabled() != null ? request.enabled() : existing.enabled();
        boolean scheduleEnabled = request.digestScheduleEnabled() != null
                ? request.digestScheduleEnabled()
                : Boolean.TRUE.equals(existing.digestScheduleEnabled());
        String existingScheduleTime = (existing.digestScheduleTime() != null && !existing.digestScheduleTime().isBlank())
                ? existing.digestScheduleTime()
                : DEFAULT_DIGEST_SCHEDULE_TIME;
        String scheduleTime = request.digestScheduleTime() != null
                ? normalizeDigestScheduleTime(request.digestScheduleTime(), existingScheduleTime)
                : existingScheduleTime;

        RadarRuleDocument updated = new RadarRuleDocument(
                existing.id(),
                existing.radarId(),
                existing.userId(),
                existing.workspaceId(),
                name,
                keywords,
                entities,
                semanticQuery,
                channelKeys,
                existing.qdrantPointId(),
                minScore,
                enabled,
                existing.originClusterId(),
                existing.lastViewedAt(),
                existing.lastMatchedAt(),
                existing.latestDigest(),
                scheduleEnabled,
                scheduleTime,
                existing.lastScheduledDigestDay(),
                existing.createdAt(),
                Instant.now(),
                existing.schemaVersion() != null ? existing.schemaVersion() : RadarRuleDocument.CURRENT_SCHEMA_VERSION
        );
        RadarRuleDocument saved = radarRuleRepository.save(updated);
        publishSyncEvent("radar.upserted", saved);
        return toResponse(saved);
    }

    public void deleteRadar(String userId, String radarId) {
        RadarRuleDocument existing = radarRuleRepository.findByRadarIdAndUserId(radarId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "radar not found"));
        radarRuleRepository.delete(existing);
        publishSyncEvent("radar.deleted", existing);
    }

    private void publishSyncEvent(String eventType, RadarRuleDocument radar) {
        publishSyncEvent(eventType, radar, radarSyncPublisher, objectMapper);
    }

    static void publishSyncEvent(
            String eventType,
            RadarRuleDocument radar,
            RadarSyncPublisher publisher,
            ObjectMapper mapper
    ) {
        RadarSyncPayload payload = new RadarSyncPayload(
                radar.radarId(),
                radar.userId(),
                radar.name(),
                radar.semanticQuery() != null ? radar.semanticQuery() : "",
                safeList(radar.keywords()),
                safeList(radar.entities()),
                safeList(radar.channelKeys()),
                radar.minMatchScore(),
                "radar.deleted".equals(eventType) ? false : radar.enabled()
        );
        try {
            String payloadJson = mapper.writeValueAsString(payload);
            publisher.publishRadarSync(StreamEnvelope.radarSync(eventType, null, payloadJson));
        } catch (JsonProcessingException ex) {
            throw new PulseHubException(ErrorCode.INTERNAL_ERROR, "failed to serialize radar sync payload", ex);
        }
    }

    private static List<String> sanitizeList(List<String> items) {
        if (items == null) {
            return List.of();
        }
        return items.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    private static List<String> safeList(List<String> items) {
        return items == null ? List.of() : items;
    }

    private static String normalizeDigestScheduleTime(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (!DIGEST_TIME_PATTERN.matcher(trimmed).matches()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "digest_schedule_time must be HH:mm (00:00-23:59)");
        }
        return trimmed;
    }

    public static RadarResponse toResponse(RadarRuleDocument doc) {
        return toResponse(doc, 0, 0);
    }

    public static RadarResponse toResponse(RadarRuleDocument doc, int unreadCount, int totalMatchedCount) {
        RadarRuleDocument.RadarDigestSnapshot digest = doc.latestDigest();
        String scheduleTime = (doc.digestScheduleTime() != null && !doc.digestScheduleTime().isBlank())
                ? doc.digestScheduleTime()
                : DEFAULT_DIGEST_SCHEDULE_TIME;
        return new RadarResponse(
                doc.radarId(),
                doc.name(),
                doc.semanticQuery() != null ? doc.semanticQuery() : "",
                safeList(doc.keywords()),
                safeList(doc.entities()),
                safeList(doc.channelKeys()),
                doc.minMatchScore(),
                doc.enabled(),
                doc.originClusterId(),
                doc.lastViewedAt(),
                doc.lastMatchedAt(),
                unreadCount,
                totalMatchedCount,
                digest != null ? digest.summary() : null,
                digest != null ? digest.generatedAt() : null,
                Boolean.TRUE.equals(doc.digestScheduleEnabled()),
                scheduleTime,
                doc.lastScheduledDigestDay(),
                doc.createdAt(),
                doc.updatedAt()
        );
    }
}
