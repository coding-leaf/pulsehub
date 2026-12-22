package com.pulsehub.api.messaging;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class SummaryCompletedHandlerTest {

    @Test
    void bumpsChannelCacheVersionKeyWithoutKeysScan() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        SummaryCompletedHandler handler = new SummaryCompletedHandler(redisTemplate, new ObjectMapper());
        StreamEnvelope envelope = new StreamEnvelope(
                "evt_msg_done",
                "summary.completed",
                "0.2",
                Instant.parse("2026-11-25T10:31:00Z"),
                "tr_1",
                "worker-py",
                "{\"cluster_id\":\"evt_1\",\"channel_key\":\"ai_tech\",\"status\":\"ready\"}"
        );

        handler.handleEnvelope(envelope);

        verify(valueOps).increment("pulse:cache:events:ver:ai_tech");
        verify(redisTemplate).expire("pulse:cache:events:ver:ai_tech", Duration.ofHours(24));
    }

    @Test
    void ignoresBlankOrMalformedPayloadsGracefully() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        SummaryCompletedHandler handler = new SummaryCompletedHandler(redisTemplate, new ObjectMapper());

        handler.handleEnvelope(new StreamEnvelope(
                "evt_bad",
                "summary.completed",
                "0.2",
                Instant.now(),
                "tr_bad",
                "worker-py",
                "{bad-json"
        ));

        verifyNoInteractions(redisTemplate);
    }

    @Test
    void propagatesRedisCacheInvalidationFailureInsteadOfSwallowing() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment("pulse:cache:events:ver:ai_tech"))
                .thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("redis down"));

        SummaryCompletedHandler handler = new SummaryCompletedHandler(redisTemplate, new ObjectMapper());
        StreamEnvelope envelope = new StreamEnvelope(
                "evt_msg_err",
                "summary.completed",
                "1.0",
                Instant.now(),
                "tr_err",
                "worker-py",
                "{\"cluster_id\":\"evt_1\",\"channel_key\":\"ai_tech\",\"status\":\"ready\"}"
        );

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> handler.handleEnvelope(envelope))
                .isInstanceOf(org.springframework.data.redis.RedisConnectionFailureException.class);
    }
}
