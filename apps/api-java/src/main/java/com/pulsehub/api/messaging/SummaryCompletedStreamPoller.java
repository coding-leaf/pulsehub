package com.pulsehub.api.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Config-guarded Redis Stream consumer poller for {@code pulse:summary_completed}.
 * Active whenever {@code pulsehub.streams.enabled=true}. Inherits PEL reclaim and DLQ routing.
 */
@Component
@ConditionalOnProperty(prefix = "pulsehub.streams", name = "enabled", havingValue = "true")
public class SummaryCompletedStreamPoller extends AbstractRedisStreamPoller {

    private final SummaryCompletedHandler handler;

    @Autowired
    public SummaryCompletedStreamPoller(
            StringRedisTemplate redisTemplate,
            SummaryCompletedHandler handler,
            DlqPublisher dlqPublisher
    ) {
        super(
                redisTemplate,
                dlqPublisher,
                StreamTopics.SUMMARY_COMPLETED,
                StreamTopics.CG_API_EVENTS,
                "api-java"
        );
        this.handler = handler;
    }

    public SummaryCompletedStreamPoller(StringRedisTemplate redisTemplate, SummaryCompletedHandler handler) {
        this(redisTemplate, handler, new DlqPublisher(redisTemplate, new ObjectMapper()));
    }

    @Scheduled(fixedDelayString = "${pulsehub.streams.poll-delay-ms:2000}")
    public void pollSummaryCompleted() {
        poll();
    }

    @Override
    protected void handleEnvelope(StreamEnvelope envelope) {
        handler.handleEnvelope(envelope);
    }
}
