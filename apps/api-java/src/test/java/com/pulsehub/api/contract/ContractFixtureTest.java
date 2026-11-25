package com.pulsehub.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.messaging.StreamEnvelope;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ContractFixtureTest {

    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void eventDetailFixtureRoundtripsSnakeCaseCleanly() throws IOException {
        String raw = Files.readString(resolveFixture("event_detail_sample.json"));
        EventDetailResponse detail = objectMapper.readValue(raw, EventDetailResponse.class);

        assertThat(detail.eventId()).isEqualTo("evt_01j9xsample01");
        assertThat(detail.clusterId()).isEqualTo("evt_01j9xsample01");
        assertThat(detail.channelKey()).isEqualTo("ai_tech");
        assertThat(detail.summaryStatus()).isEqualTo("ready");
        assertThat(detail.keyMetrics()).hasSize(2);
        assertThat(detail.sourceMosaic()).hasSize(3);
        assertThat(detail.timeline()).hasSize(3);
        assertThat(detail.citations()).hasSize(3);
        assertThat(detail.citations().get(0).verbatimQuote()).contains("1024 维稠密向量");

        JsonNode reserialized = objectMapper.readTree(objectMapper.writeValueAsString(detail));
        assertThat(reserialized.has("event_id")).isTrue();
        assertThat(reserialized.has("summary_lead")).isTrue();
        assertThat(reserialized.get("citations").get(0).has("verbatim_quote")).isTrue();
        assertThat(reserialized.get("citations").get(0).has("cite_id")).isTrue();
    }

    @Test
    void streamEnvelopeFixturesRoundtripSnakeCaseCleanly() throws IOException {
        for (String name : new String[]{"stream_summary_request.json", "stream_summary_completed.json"}) {
            String raw = Files.readString(resolveFixture(name));
            StreamEnvelope envelope = objectMapper.readValue(raw, StreamEnvelope.class);

            assertThat(envelope.schemaVersion()).isEqualTo("0.2");
            assertThat(envelope.eventId()).isNotBlank();
            assertThat(envelope.traceId()).isNotBlank();
            assertThat(envelope.payload()).isNotBlank();

            JsonNode reserialized = objectMapper.readTree(objectMapper.writeValueAsString(envelope));
            assertThat(reserialized.has("event_id")).isTrue();
            assertThat(reserialized.has("event_type")).isTrue();
            assertThat(reserialized.has("schema_version")).isTrue();
            assertThat(reserialized.has("occurred_at")).isTrue();
            assertThat(reserialized.has("trace_id")).isTrue();
        }
    }

    private static Path resolveFixture(String filename) {
        Path fromModule = Path.of("..", "..", "contracts", "fixtures", filename);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        Path fromRoot = Path.of("contracts", "fixtures", filename);
        if (Files.exists(fromRoot)) {
            return fromRoot;
        }
        throw new IllegalStateException("Cannot locate contract fixture: " + filename);
    }
}
