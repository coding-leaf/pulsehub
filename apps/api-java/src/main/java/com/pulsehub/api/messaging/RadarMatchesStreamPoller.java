package com.pulsehub.api.messaging;

import com.pulsehub.api.notification.RadarMatchDeliveryService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Config-guarded Redis Stream consumer poller for {@code pulse:radar_matches}
 * ({@code cg-api-notifications}). Reclaims idle pending messages and routes
 * poison-pill entries to {@code pulse:dlq} after 3 failed attempts.
 */
@Component
@ConditionalOnProperty(prefix = "pulsehub.streams", name = "enabled", havingValue = "true")
public class RadarMatchesStreamPoller extends AbstractRedisStreamPoller {

    private final RadarMatchDeliveryService deliveryService;

    public RadarMatchesStreamPoller(
            StringRedisTemplate redisTemplate,
            RadarMatchDeliveryService deliveryService,
            DlqPublisher dlqPublisher
    ) {
        super(
                redisTemplate,
                dlqPublisher,
                StreamTopics.RADAR_MATCHES,
                StreamTopics.CG_API_NOTIFICATIONS,
                "api-java-notify"
        );
        this.deliveryService = deliveryService;
    }

    @Scheduled(fixedDelayString = "${pulsehub.streams.poll-delay-ms:2000}")
    public void pollRadarMatches() {
        poll();
    }

    @Override
    protected void handleEnvelope(StreamEnvelope envelope) {
        deliveryService.processMatchEnvelope(envelope);
    }
}
