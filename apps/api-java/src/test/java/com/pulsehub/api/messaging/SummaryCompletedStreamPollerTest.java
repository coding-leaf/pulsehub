package com.pulsehub.api.messaging;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class SummaryCompletedStreamPollerTest {

    @Test
    @SuppressWarnings("unchecked")
    void retriesCreateGroupAfterTransientFailureAndRecoversFromNoGroup() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        SummaryCompletedHandler handler = mock(SummaryCompletedHandler.class);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);

        when(streamOps.createGroup(eq(StreamTopics.SUMMARY_COMPLETED), any(ReadOffset.class), eq(StreamTopics.CG_API_EVENTS)))
                .thenThrow(new RedisConnectionFailureException("redis down"))
                .thenReturn("OK")
                .thenThrow(new RuntimeException("BUSYGROUP Consumer Group name already exists"));

        when(streamOps.pending(eq(StreamTopics.SUMMARY_COMPLETED), eq(StreamTopics.CG_API_EVENTS),
                any(org.springframework.data.domain.Range.class), eq(20L)))
                .thenReturn(new org.springframework.data.redis.connection.stream.PendingMessages(
                        StreamTopics.CG_API_EVENTS, List.of()));

        when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
                .thenThrow(new RuntimeException("NOGROUP No such key"))
                .thenReturn(List.of());

        SummaryCompletedStreamPoller poller = new SummaryCompletedStreamPoller(redisTemplate, handler);

        // 1st poll: transient failure -> must NOT mark groupInitialized=true
        poller.pollSummaryCompleted();
        // 2nd poll: createGroup succeeds, read hits NOGROUP -> resets groupInitialized=false
        poller.pollSummaryCompleted();
        // 3rd poll: createGroup retried (BUSYGROUP treated as initialized) and read succeeds
        poller.pollSummaryCompleted();

        verify(streamOps, times(3)).createGroup(
                eq(StreamTopics.SUMMARY_COMPLETED),
                any(ReadOffset.class),
                eq(StreamTopics.CG_API_EVENTS)
        );
        verify(streamOps, times(2)).read(
                any(Consumer.class),
                any(StreamReadOptions.class),
                any(StreamOffset.class)
        );
    }
}
