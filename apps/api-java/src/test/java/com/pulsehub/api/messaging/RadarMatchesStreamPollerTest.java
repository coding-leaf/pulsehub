package com.pulsehub.api.messaging;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.notification.RadarMatchDeliveryService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class RadarMatchesStreamPollerTest {

    @Test
    @SuppressWarnings("unchecked")
    void retriesGroupInitOnTransientErrorAndRoutesPoisonPillToDlqAfter3Attempts() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        RadarMatchDeliveryService deliveryService = mock(RadarMatchDeliveryService.class);
        DlqPublisher dlqPublisher = mock(DlqPublisher.class);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);

        when(streamOps.createGroup(eq(StreamTopics.RADAR_MATCHES), any(ReadOffset.class), eq(StreamTopics.CG_API_NOTIFICATIONS)))
                .thenThrow(new RedisConnectionFailureException("redis down"))
                .thenReturn("OK")
                .thenThrow(new RuntimeException("BUSYGROUP already exists"));

        when(streamOps.pending(eq(StreamTopics.RADAR_MATCHES), eq(StreamTopics.CG_API_NOTIFICATIONS), any(Range.class), eq(20L)))
                .thenReturn(new PendingMessages(StreamTopics.CG_API_NOTIFICATIONS, List.of()));

        MapRecord<String, Object, Object> badRecord = StreamRecords.newRecord()
                .in(StreamTopics.RADAR_MATCHES)
                .withId(RecordId.of("1700000000000-0"))
                .ofMap(Map.of(
                        "event_id", "evt_msg_bad",
                        "event_type", "radar.matched",
                        "schema_version", "0.3",
                        "occurred_at", "2026-11-25T14:00:05Z",
                        "trace_id", "tr_bad",
                        "producer", "worker-py",
                        "payload", "{bad-json"
                ));

        when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
                .thenThrow(new RuntimeException("NOGROUP"))
                .thenReturn(List.of(badRecord))
                .thenReturn(List.of(badRecord))
                .thenReturn(List.of(badRecord));

        doThrow(new IllegalArgumentException("invalid json")).when(deliveryService).processMatchEnvelope(any());

        RadarMatchesStreamPoller poller = new RadarMatchesStreamPoller(redisTemplate, deliveryService, dlqPublisher);

        // 1st poll: transient createGroup error -> does not mark initialized
        poller.pollRadarMatches();
        // 2nd poll: createGroup succeeds, read hits NOGROUP -> resets groupInitialized
        poller.pollRadarMatches();
        // 3rd, 4th, 5th polls: process badRecord 3 times -> routes to DLQ and XACKs on 3rd failure
        poller.pollRadarMatches();
        poller.pollRadarMatches();
        poller.pollRadarMatches();

        verify(streamOps, times(3)).createGroup(
                eq(StreamTopics.RADAR_MATCHES),
                any(ReadOffset.class),
                eq(StreamTopics.CG_API_NOTIFICATIONS)
        );
        verify(dlqPublisher, times(1)).publishDeadLetter(
                eq(StreamTopics.RADAR_MATCHES),
                eq("1700000000000-0"),
                eq("invalid json"),
                anyInt(),
                any()
        );
        verify(streamOps, times(1)).acknowledge(
                StreamTopics.RADAR_MATCHES,
                StreamTopics.CG_API_NOTIFICATIONS,
                RecordId.of("1700000000000-0")
        );
    }
}
