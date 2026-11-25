package com.pulsehub.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.messaging.OpsCommandPayload;
import com.pulsehub.api.messaging.RadarMatchPayload;
import com.pulsehub.api.messaging.RadarSyncPayload;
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
        assertThat(detail.coverImageUrl()).isEqualTo("https://img.ithome.com/newsuploadfiles/2026/11/sample-cover.jpg");
        assertThat(detail.summaryStatus()).isEqualTo("ready");
        assertThat(detail.keyMetrics()).hasSize(2);
        assertThat(detail.sourceMosaic()).hasSize(3);
        assertThat(detail.timeline()).hasSize(3);
        assertThat(detail.citations()).hasSize(3);
        assertThat(detail.citations().get(0).verbatimQuote()).contains("1024 维稠密向量");

        JsonNode reserialized = objectMapper.readTree(objectMapper.writeValueAsString(detail));
        assertThat(reserialized.has("event_id")).isTrue();
        assertThat(reserialized.has("summary_lead")).isTrue();
        assertThat(reserialized.get("cover_image_url").asText())
                .isEqualTo("https://img.ithome.com/newsuploadfiles/2026/11/sample-cover.jpg");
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

    @Test
    void slice2RadarStreamFixturesRoundtripSnakeCaseCleanly() throws IOException {
        JsonNode syncNode = objectMapper.readTree(Files.readString(resolveFixture("stream_radar_sync.json")));
        assertThat(syncNode.get("schema_version").asText()).isEqualTo("0.3");
        assertThat(syncNode.get("event_type").asText()).isEqualTo("radar.upserted");
        RadarSyncPayload syncPayload = objectMapper.treeToValue(syncNode.get("payload"), RadarSyncPayload.class);
        assertThat(syncPayload.radarId()).isEqualTo("rad_01j9xradar01");
        assertThat(syncPayload.userId()).isEqualTo("usr_01j9xuser01");
        assertThat(syncPayload.keywords()).contains("核电", "C919");
        assertThat(syncPayload.minMatchScore()).isEqualTo(0.62);
        assertThat(syncPayload.enabled()).isTrue();

        JsonNode syncReserialized = objectMapper.readTree(objectMapper.writeValueAsString(syncPayload));
        assertThat(syncReserialized.has("radar_id")).isTrue();
        assertThat(syncReserialized.has("semantic_query")).isTrue();
        assertThat(syncReserialized.has("channel_keys")).isTrue();
        assertThat(syncReserialized.has("min_match_score")).isTrue();

        JsonNode matchNode = objectMapper.readTree(Files.readString(resolveFixture("stream_radar_match.json")));
        assertThat(matchNode.get("schema_version").asText()).isEqualTo("0.3");
        assertThat(matchNode.get("event_type").asText()).isEqualTo("radar.matched");
        RadarMatchPayload matchPayload = objectMapper.treeToValue(matchNode.get("payload"), RadarMatchPayload.class);
        assertThat(matchPayload.radarId()).isEqualTo("rad_01j9xradar01");
        assertThat(matchPayload.eventId()).isEqualTo("evt_01j9xcluster01");
        assertThat(matchPayload.matchedTerms()).containsExactly("核电", "中广核");
        assertThat(matchPayload.idempotencyKey()).isEqualTo("rm:usr_01j9xuser01:rad_01j9xradar01:evt_01j9xcluster01");

        JsonNode matchReserialized = objectMapper.readTree(objectMapper.writeValueAsString(matchPayload));
        assertThat(matchReserialized.has("match_score")).isTrue();
        assertThat(matchReserialized.has("matched_terms")).isTrue();
        assertThat(matchReserialized.has("idempotency_key")).isTrue();
    }

    @Test
    void slice4OpsCommandFixtureRoundtripsSnakeCaseCleanly() throws IOException {
        JsonNode opsNode = objectMapper.readTree(Files.readString(resolveFixture("stream_ops_command.json")));
        assertThat(opsNode.get("schema_version").asText()).isEqualTo("1.0");
        assertThat(opsNode.get("event_type").asText()).isEqualTo("crawl.trigger");
        assertThat(opsNode.get("producer").asText()).isEqualTo("api-java");
        assertThat(opsNode.get("trace_id").asText()).isEqualTo("tr_ops_cmd_001");

        OpsCommandPayload payload = objectMapper.treeToValue(opsNode.get("payload"), OpsCommandPayload.class);
        assertThat(payload.commandId()).isEqualTo("cmd_01j9xops001");
        assertThat(payload.sourceId()).isEqualTo("ithome");
        assertThat(payload.days()).isEqualTo(7);
        assertThat(payload.operatorId()).isEqualTo("usr_admin_01");

        JsonNode reserialized = objectMapper.readTree(objectMapper.writeValueAsString(payload));
        assertThat(reserialized.get("command_id").asText()).isEqualTo("cmd_01j9xops001");
        assertThat(reserialized.get("source_id").asText()).isEqualTo("ithome");
        assertThat(reserialized.get("days").asInt()).isEqualTo(7);
        assertThat(reserialized.get("operator_id").asText()).isEqualTo("usr_admin_01");
    }

    @Test
    void slice5AiRequestAndQaAnswerFixturesRoundtripSnakeCaseCleanly() throws IOException {
        JsonNode aiReqNode = objectMapper.readTree(Files.readString(resolveFixture("stream_ai_request.json")));
        assertThat(aiReqNode.get("schema_version").asText()).isEqualTo("0.5");
        assertThat(aiReqNode.get("event_type").asText()).isEqualTo("qa.ask");
        assertThat(aiReqNode.get("producer").asText()).isEqualTo("api-java");
        assertThat(aiReqNode.get("payload").get("reply_key").asText())
                .isEqualTo("pulse:rpc:reply:air_01j9xqa01");

        String qaRaw = Files.readString(resolveFixture("qa_answer_sample.json"));
        QaAskResponse qaResponse = objectMapper.readValue(qaRaw, QaAskResponse.class);
        assertThat(qaResponse.qaId()).isEqualTo("qa_01j9xsample01");
        assertThat(qaResponse.scopeType()).isEqualTo("event");
        assertThat(qaResponse.insufficientEvidence()).isFalse();
        assertThat(qaResponse.safetyStatus()).isEqualTo("passed");
        assertThat(qaResponse.keyPoints()).hasSize(1);
        assertThat(qaResponse.citations()).hasSize(1);

        JsonNode qaReserialized = objectMapper.readTree(objectMapper.writeValueAsString(qaResponse));
        assertThat(qaReserialized.has("qa_id")).isTrue();
        assertThat(qaReserialized.has("key_points")).isTrue();
        assertThat(qaReserialized.has("insufficient_evidence")).isTrue();
        assertThat(qaReserialized.has("safety_status")).isTrue();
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
