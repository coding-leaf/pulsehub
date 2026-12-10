package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pulsehub.api.api.dto.AdminAiBudgetPayload;
import com.pulsehub.api.api.dto.AdminDlqListPayload;
import com.pulsehub.api.api.dto.AdminDlqReplayPayload;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminPipelineRunItem;
import com.pulsehub.api.api.dto.AdminSafetyStatsPayload;
import com.pulsehub.api.api.dto.AdminSourceItem;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Range;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class AdminOpsServiceTest {

    private MongoTemplate mongoTemplate;
    private StringRedisTemplate redisTemplate;
    private StreamOperations<String, Object, Object> streamOps;
    private SlidingWindowRateLimiter rateLimiter;
    private ObjectMapper objectMapper;
    private OpsCommandPublisher opsCommandPublisher;
    private AdminOpsService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        redisTemplate = mock(StringRedisTemplate.class);
        streamOps = mock(StreamOperations.class);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        rateLimiter = mock(SlidingWindowRateLimiter.class);
        objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        opsCommandPublisher = new OpsCommandPublisher(redisTemplate, objectMapper);
        service = new AdminOpsService(mongoTemplate, redisTemplate, opsCommandPublisher, rateLimiter, objectMapper);
    }

    @Test
    void listSourcesSortsByRegionChannelAndSourceId() {
        Document s1 = new Document("source_id", "reuters_tech")
                .append("name", "Reuters Tech")
                .append("region", "overseas")
                .append("connector_type", "rss")
                .append("default_channel_key", "ai_tech")
                .append("use_proxy", true)
                .append("max_items_per_run", 20)
                .append("enabled", true)
                .append("circuit_state", "open")
                .append("failure_count", 4);
        Document s2 = new Document("source_id", "ithome")
                .append("name", "IT之家")
                .append("region", "domestic")
                .append("connector_type", "rss")
                .append("default_channel_key", "ai_tech")
                .append("use_proxy", false)
                .append("max_items_per_run", 30)
                .append("enabled", true)
                .append("circuit_state", "closed")
                .append("failure_count", 0);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("sources")))
                .thenReturn(List.of(s1, s2));

        List<AdminSourceItem> result = service.listSources();

        assertThat(result).extracting(AdminSourceItem::sourceId).containsExactly("ithome", "reuters_tech");
        assertThat(result.get(1).useProxy()).isTrue();
        assertThat(result.get(1).circuitState()).isEqualTo("open");
    }

    @Test
    void updateSourceEnabledThrows40401WhenSourceMissing() {
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(Document.class), eq("sources"))).thenReturn(null);

        assertThatThrownBy(() -> service.updateSourceEnabled("missing_src", false))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    @SuppressWarnings("unchecked")
    void resetSourceCircuitResetsMongoFieldsAndPublishesOpsEnvelope() throws Exception {
        Document updated = new Document("source_id", "36kr")
                .append("name", "36氪")
                .append("region", "domestic")
                .append("connector_type", "rss")
                .append("default_channel_key", "ai_tech")
                .append("enabled", true)
                .append("circuit_state", "closed")
                .append("failure_count", 0);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(Document.class), eq("sources"))).thenReturn(updated);
        when(streamOps.add(any(MapRecord.class), any(RedisStreamCommands.XAddOptions.class)))
                .thenReturn(RecordId.of("1732548600000-0"));

        AdminOpsCommandPayload result = service.resetSourceCircuit("36kr", "usr_admin_01");

        assertThat(result.accepted()).isTrue();
        assertThat(result.eventType()).isEqualTo("source.reset_circuit");
        assertThat(result.sourceId()).isEqualTo("36kr");
        assertThat(result.commandId()).startsWith("cmd_");

        ArgumentCaptor<Update> updateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), updateCaptor.capture(), any(FindAndModifyOptions.class),
                eq(Document.class), eq("sources"));
        Document setDoc = updateCaptor.getValue().getUpdateObject().get("$set", Document.class);
        assertThat(setDoc.getString("circuit_state")).isEqualTo("closed");
        assertThat(setDoc.getInteger("failure_count")).isEqualTo(0);
        assertThat(setDoc.containsKey("circuit_open_until")).isTrue();
        assertThat(setDoc.get("circuit_open_until")).isNull();
        assertThat(setDoc.containsKey("last_error")).isTrue();
        assertThat(setDoc.get("last_error")).isNull();

        ArgumentCaptor<MapRecord<String, String, String>> recordCaptor = ArgumentCaptor.forClass(MapRecord.class);
        verify(streamOps).add(recordCaptor.capture(), any(RedisStreamCommands.XAddOptions.class));
        MapRecord<String, String, String> published = recordCaptor.getValue();
        assertThat(published.getStream()).isEqualTo(StreamTopics.OPS_COMMANDS);
        assertThat(published.getValue().get("event_type")).isEqualTo("source.reset_circuit");
        assertThat(published.getValue().get("schema_version")).isEqualTo("1.0");
        assertThat(published.getValue().get("producer")).isEqualTo("api-java");
        var payloadJson = objectMapper.readTree(published.getValue().get("payload"));
        assertThat(payloadJson.get("command_id").asText()).isEqualTo(result.commandId());
        assertThat(payloadJson.get("source_id").asText()).isEqualTo("36kr");
        assertThat(payloadJson.get("operator_id").asText()).isEqualTo("usr_admin_01");
    }

    @Test
    @SuppressWarnings("unchecked")
    void triggerCrawlValidatesSourceRateLimitAndPublishesEnvelope() throws Exception {
        when(mongoTemplate.exists(any(Query.class), eq("sources"))).thenReturn(true);
        doNothing().when(rateLimiter).checkAllowed(RateLimitPolicies.ADMIN_CRAWL, "usr_admin_01");
        when(streamOps.add(any(MapRecord.class), any(RedisStreamCommands.XAddOptions.class)))
                .thenReturn(RecordId.of("1732548600001-0"));

        AdminOpsCommandPayload result = service.triggerCrawl("ithome", "usr_admin_01");

        assertThat(result.accepted()).isTrue();
        assertThat(result.eventType()).isEqualTo("crawl.trigger");
        assertThat(result.sourceId()).isEqualTo("ithome");

        verify(rateLimiter).checkAllowed(RateLimitPolicies.ADMIN_CRAWL, "usr_admin_01");
        ArgumentCaptor<MapRecord<String, String, String>> recordCaptor = ArgumentCaptor.forClass(MapRecord.class);
        verify(streamOps).add(recordCaptor.capture(), any(RedisStreamCommands.XAddOptions.class));
        Map<String, String> fields = recordCaptor.getValue().getValue();
        assertThat(fields.get("event_type")).isEqualTo("crawl.trigger");
        assertThat(fields.get("schema_version")).isEqualTo("1.0");
        var payloadJson = objectMapper.readTree(fields.get("payload"));
        assertThat(payloadJson.get("source_id").asText()).isEqualTo("ithome");
        assertThat(payloadJson.get("operator_id").asText()).isEqualTo("usr_admin_01");
    }

    @Test
    void triggerCrawlRejectsUnknownSourceAndEnforcesRateLimiter() {
        when(mongoTemplate.exists(any(Query.class), eq("sources"))).thenReturn(false);

        assertThatThrownBy(() -> service.triggerCrawl("nonexistent_src", "usr_admin_01"))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));

        doThrow(new PulseHubException(ErrorCode.RATE_LIMITED, "rate limit exceeded"))
                .when(rateLimiter).checkAllowed(RateLimitPolicies.ADMIN_CRAWL, "usr_admin_01");

        assertThatThrownBy(() -> service.triggerCrawl(null, "usr_admin_01"))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.RATE_LIMITED));
    }

    @Test
    void listPipelineRunsMapsSourceStatsAndValidatesLimit() {
        Document runDoc = new Document("run_id", "run_001")
                .append("trigger", "manual")
                .append("trace_id", "tr_run_001")
                .append("started_at", Date.from(Instant.parse("2026-11-25T12:00:00Z")))
                .append("finished_at", Date.from(Instant.parse("2026-11-25T12:01:00Z")))
                .append("status", "partial")
                .append("articles_fetched", 42)
                .append("articles_new", 12)
                .append("clusters_updated", 5)
                .append("stage1_passed", 4)
                .append("stage1_blocked", 1)
                .append("stage2_ready", 3)
                .append("error_summary", "1 source timed out")
                .append("sources_stats", List.of(
                        new Document("source_id", "ithome")
                                .append("fetched", 20)
                                .append("inserted", 8)
                                .append("status", "ok")
                                .append("duration_ms", 350L)
                ));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("pipeline_runs")))
                .thenReturn(List.of(runDoc));

        List<AdminPipelineRunItem> runs = service.listPipelineRuns(20);
        assertThat(runs).hasSize(1);
        assertThat(runs.get(0).runId()).isEqualTo("run_001");
        assertThat(runs.get(0).sourcesStats()).hasSize(1);
        assertThat(runs.get(0).sourcesStats().get(0).sourceId()).isEqualTo("ithome");

        assertThatThrownBy(() -> service.listPipelineRuns(51))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
    }

    @Test
    void getSafetyStatsProjectsOnlyMetadataAndNeverLeaksBlockedTitlesOrUrls() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Instant todayTs = today.atStartOfDay(ZoneOffset.UTC).plusHours(2).toInstant();
        Instant yesterdayTs = today.minusDays(1).atStartOfDay(ZoneOffset.UTC).plusHours(3).toInstant();

        Document passedDoc = new Document("safety_status", "passed")
                .append("updated_at", Date.from(todayTs));
        Document blockedDocWithTitle = new Document("safety_status", "blocked")
                .append("safety_reason", "investment_advice")
                .append("updated_at", Date.from(todayTs))
                .append("representative_title", "SECRET_BLOCKED_TITLE_DO_NOT_LEAK")
                .append("url", "https://secret-blocked.example.com/article");
        Document blockedDocBlankReason = new Document("safety_status", "blocked")
                .append("safety_reason", "   ")
                .append("updated_at", Date.from(yesterdayTs));
        Document pendingDoc = new Document("safety_status", "pending")
                .append("updated_at", Date.from(todayTs));

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("event_clusters")))
                .thenReturn(List.of(passedDoc, blockedDocWithTitle, blockedDocBlankReason, pendingDoc));

        AdminSafetyStatsPayload stats = service.getSafetyStats(3);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(queryCaptor.capture(), eq(Document.class), eq("event_clusters"));
        Document fields = queryCaptor.getValue().getFieldsObject();
        assertThat(fields.get("safety_status")).isEqualTo(1);
        assertThat(fields.get("safety_reason")).isEqualTo(1);
        assertThat(fields.get("updated_at")).isEqualTo(1);
        assertThat(fields.containsKey("representative_title")).isFalse();
        assertThat(fields.containsKey("url")).isFalse();

        assertThat(stats.days()).isEqualTo(3);
        assertThat(stats.totalPassed()).isEqualTo(1L);
        assertThat(stats.totalBlocked()).isEqualTo(2L);
        assertThat(stats.totalPending()).isEqualTo(1L);
        assertThat(stats.reasonCounts()).extracting(AdminSafetyStatsPayload.ReasonCount::reason)
                .containsExactlyInAnyOrder("investment_advice", "unspecified");
        assertThat(stats.dailySeries()).hasSize(3);
        assertThat(stats.dailySeries().get(0).passed()).isEqualTo(0L);
        assertThat(stats.dailySeries().get(0).blocked()).isEqualTo(0L);

        String serialized = objectMapper.writeValueAsString(stats);
        assertThat(serialized).doesNotContain("SECRET_BLOCKED_TITLE_DO_NOT_LEAK");
        assertThat(serialized).doesNotContain("secret-blocked.example.com");
        assertThat(serialized).doesNotContain("representative_title");
    }

    @Test
    void listDlqParsesStreamRecordsAndTotalCount() {
        when(streamOps.size(StreamTopics.DLQ)).thenReturn(1L);
        Map<Object, Object> raw = new LinkedHashMap<>();
        raw.put("event_id", "evt_dlq_1");
        raw.put("event_type", "dlq.dead_letter");
        raw.put("occurred_at", "2026-11-25T15:00:00Z");
        raw.put("trace_id", "tr_dlq_1");
        raw.put("payload", """
                {"origin_stream":"pulse:summary_requests","origin_entry_id":"1732540000-0","error":"TimeoutError","attempts":3,"raw_envelope":{"event_id":"e1"}}
                """);
        MapRecord<String, Object, Object> record = StreamRecords.newRecord()
                .in(StreamTopics.DLQ)
                .withId(RecordId.of("1732548000-0"))
                .ofMap(raw);
        when(streamOps.reverseRange(eq(StreamTopics.DLQ), any(Range.class), any(Limit.class)))
                .thenReturn(List.of(record));

        AdminDlqListPayload list = service.listDlq(30);

        assertThat(list.totalCount()).isEqualTo(1L);
        assertThat(list.items()).hasSize(1);
        assertThat(list.items().get(0).entryId()).isEqualTo("1732548000-0");
        assertThat(list.items().get(0).originStream()).isEqualTo("pulse:summary_requests");
        assertThat(list.items().get(0).error()).isEqualTo("TimeoutError");
        assertThat(list.items().get(0).attempts()).isEqualTo(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void replayDlqEntryAllowsWhitelistedStreamAndRejectsDisallowedStream() {
        Map<Object, Object> allowedRaw = Map.of(
                "payload",
                """
                {"origin_stream":"pulse:ops_commands","origin_entry_id":"10-0","error":"boom","attempts":3,"raw_envelope":{"event_id":"e1","event_type":"crawl.trigger","schema_version":"1.0","occurred_at":"2026-11-25T15:00:00Z","trace_id":"tr_1","producer":"api-java","payload":"{\\"command_id\\":\\"cmd_1\\"}"}}
                """
        );
        MapRecord<String, Object, Object> allowedRecord = StreamRecords.newRecord()
                .in(StreamTopics.DLQ)
                .withId(RecordId.of("1732548100-0"))
                .ofMap(allowedRaw);
        when(streamOps.range(eq(StreamTopics.DLQ), eq(Range.closed("1732548100-0", "1732548100-0"))))
                .thenReturn(List.of(allowedRecord));
        when(streamOps.add(any(MapRecord.class), any(RedisStreamCommands.XAddOptions.class)))
                .thenReturn(RecordId.of("1732548200-0"));

        AdminDlqReplayPayload replayed = service.replayDlqEntry("1732548100-0");

        assertThat(replayed.replayed()).isTrue();
        assertThat(replayed.originStream()).isEqualTo(StreamTopics.OPS_COMMANDS);
        assertThat(replayed.replayedEntryId()).isEqualTo("1732548200-0");

        ArgumentCaptor<MapRecord<String, String, String>> addCaptor = ArgumentCaptor.forClass(MapRecord.class);
        verify(streamOps).add(addCaptor.capture(), any(RedisStreamCommands.XAddOptions.class));
        assertThat(addCaptor.getValue().getStream()).isEqualTo(StreamTopics.OPS_COMMANDS);
        assertThat(addCaptor.getValue().getValue().get("event_type")).isEqualTo("crawl.trigger");
        verify(streamOps).delete(StreamTopics.DLQ, "1732548100-0");

        Map<Object, Object> forbiddenRaw = Map.of(
                "payload",
                """
                {"origin_stream":"pulse:unknown_stream","origin_entry_id":"11-0","error":"boom","attempts":3,"raw_envelope":{"event_id":"e2"}}
                """
        );
        MapRecord<String, Object, Object> forbiddenRecord = StreamRecords.newRecord()
                .in(StreamTopics.DLQ)
                .withId(RecordId.of("1732548101-0"))
                .ofMap(forbiddenRaw);
        when(streamOps.range(eq(StreamTopics.DLQ), eq(Range.closed("1732548101-0", "1732548101-0"))))
                .thenReturn(List.of(forbiddenRecord));

        assertThatThrownBy(() -> service.replayDlqEntry("1732548101-0"))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        verify(streamOps, never()).delete(StreamTopics.DLQ, "1732548101-0");
    }

    @Test
    void resetAiBudgetCircuitResetsTodayFlagAndDefaultsWhenMissing() {
        String todayUtc = LocalDate.now(ZoneOffset.UTC).toString();
        Document updated = new Document("day", todayUtc)
                .append("circuit_open", false)
                .append("total_cost_usd", 4.12)
                .append("budget_limit_usd", 5.0);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(Document.class), eq("ai_budget_daily"))).thenReturn(updated);

        AdminAiBudgetPayload payload = service.resetAiBudgetCircuit();
        assertThat(payload.day()).isEqualTo(todayUtc);
        assertThat(payload.circuitOpen()).isFalse();
        assertThat(payload.totalCostUsd()).isEqualTo(4.12);
        assertThat(payload.budgetLimitUsd()).isEqualTo(5.0);

        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(Document.class), eq("ai_budget_daily"))).thenReturn(null);
        AdminAiBudgetPayload emptyPayload = service.resetAiBudgetCircuit();
        assertThat(emptyPayload.circuitOpen()).isFalse();
        assertThat(emptyPayload.budgetLimitUsd()).isEqualTo(5.0);
        assertThat(emptyPayload.emergencyStop()).isFalse();

        Document activeEmergencyConfig = new Document("_id", "global")
                .append("daily_budget_usd", 12.0)
                .append("emergency_stop", true);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_config")))
                .thenReturn(activeEmergencyConfig);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(Document.class), eq("ai_budget_daily"))).thenReturn(updated);
        AdminAiBudgetPayload emergencyPayload = service.resetAiBudgetCircuit();
        assertThat(emergencyPayload.circuitOpen()).isFalse();
        assertThat(emergencyPayload.budgetLimitUsd()).isEqualTo(12.0);
        assertThat(emergencyPayload.emergencyStop()).isTrue();
        verify(mongoTemplate, never()).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(Document.class), eq("ai_budget_config"));
        verify(mongoTemplate, never()).updateFirst(any(Query.class), any(Update.class), eq("ai_budget_config"));
    }
}
