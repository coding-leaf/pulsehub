package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.result.DeleteResult;
import com.pulsehub.api.api.dto.AdminChannelCreateRequest;
import com.pulsehub.api.api.dto.AdminChannelItem;
import com.pulsehub.api.api.dto.AdminChannelPatchRequest;
import com.pulsehub.api.api.dto.AdminOpsCommandPayload;
import com.pulsehub.api.api.dto.AdminSourceCreateRequest;
import com.pulsehub.api.api.dto.AdminSourceDeletePayload;
import com.pulsehub.api.api.dto.AdminSourceItem;
import com.pulsehub.api.api.dto.AdminSourcePatchRequest;
import com.pulsehub.api.api.dto.AdminSourceTestPayload;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.ChannelDocument;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.ChannelRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.SourceUrlValidator;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.connection.RedisStreamCommands;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class AdminSourceChannelServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SourceUrlValidator sourceUrlValidator = new SourceUrlValidator();
    private final AuthenticatedUser admin =
            new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro");

    private MongoTemplate mongoTemplate;
    private ChannelRepository channelRepository;
    private StringRedisTemplate redisTemplate;
    private StreamOperations<String, Object, Object> streamOps;
    private ValueOperations<String, String> valueOps;
    private SlidingWindowRateLimiter rateLimiter;
    private AdminAuditLogService auditLogService;
    private OpsCommandPublisher opsCommandPublisher;
    private HttpClient httpClient;
    private AdminSourceChannelService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        channelRepository = mock(ChannelRepository.class);
        redisTemplate = mock(StringRedisTemplate.class);
        streamOps = mock(StreamOperations.class);
        valueOps = mock(ValueOperations.class);
        rateLimiter = mock(SlidingWindowRateLimiter.class);
        auditLogService = mock(AdminAuditLogService.class);
        opsCommandPublisher = new OpsCommandPublisher(redisTemplate, objectMapper);
        httpClient = mock(HttpClient.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);

        service = new AdminSourceChannelService(
                mongoTemplate,
                channelRepository,
                redisTemplate,
                rateLimiter,
                sourceUrlValidator,
                auditLogService,
                opsCommandPublisher,
                objectMapper,
                httpClient
        );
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
    void resetSourceCircuitResetsMongoFieldsPublishesOpsEnvelopeAndAudits() throws Exception {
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

        AdminOpsCommandPayload result = service.resetSourceCircuit("36kr", admin, "127.0.0.1");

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
        assertThat(payloadJson.get("operator_id").asText()).isEqualTo("usr_admin");

        ArgumentCaptor<AdminAuditLogService.AuditEntryInput> auditCaptor =
                ArgumentCaptor.forClass(AdminAuditLogService.AuditEntryInput.class);
        verify(auditLogService).record(auditCaptor.capture());
        assertThat(auditCaptor.getValue().action()).isEqualTo("source.reset_circuit");
        assertThat(auditCaptor.getValue().targetId()).isEqualTo("36kr");
    }

    @Test
    void sourceUrlValidatorBlocksSsrfSchemesHostsAndPrivateIps() {
        assertThat(sourceUrlValidator.validate("https://www.ithome.com/rss/").getHost())
                .isEqualTo("www.ithome.com");
        assertThat(sourceUrlValidator.validate("http://example.org/feed.xml").getHost())
                .isEqualTo("example.org");

        for (String badUrl : List.of(
                "",
                "file:///etc/passwd",
                "ftp://example.com/feed",
                "https://user:pass@example.com/rss",
                "http://localhost/rss",
                "http://sub.localhost/rss",
                "http://printer.local/rss",
                "http://mongo.internal/rss",
                "http://127.0.0.1/rss",
                "http://169.254.169.254/latest/meta-data",
                "http://10.0.0.1/rss",
                "http://172.16.0.5/rss",
                "http://192.168.1.10/rss",
                "http://100.64.0.1/rss",
                "http://0.0.0.0/rss",
                "http://[::1]/rss",
                "http://[fc00::1]/rss",
                "http://[::ffff:127.0.0.1]/rss",
                "http://[::ffff:10.0.0.5]/rss"
        )) {
            assertThatThrownBy(() -> sourceUrlValidator.validate(badUrl))
                    .as("Expected SSRF rejection for URL: %s", badUrl)
                    .isInstanceOf(PulseHubException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);
        }
    }

    @Test
    void sourceCrudValidatesUniquenessChannelSsrfAndWritesAuditLogs() {
        ChannelDocument aiTech = new ChannelDocument(
                "ch_1", "ai_tech", "AI 与科技", "desc", 1, true,
                new ChannelDocument.CompliancePolicy(true, true), "0.9", Instant.now()
        );
        when(channelRepository.findByChannelKey("ai_tech")).thenReturn(Optional.of(aiTech));
        when(channelRepository.findByChannelKey("missing_ch")).thenReturn(Optional.empty());
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("sources"))).thenReturn(null);

        AdminSourceCreateRequest createReq = new AdminSourceCreateRequest(
                "custom_rss", "自定义源", "domestic", "rss", "https://example.org/rss.xml",
                false, "ai_tech", 20, true
        );
        AdminSourceItem created = service.createSource(createReq, admin, "127.0.0.1");
        assertThat(created.sourceId()).isEqualTo("custom_rss");
        assertThat(created.baseUrl()).isEqualTo("https://example.org/rss.xml");
        assertThat(created.circuitState()).isEqualTo("closed");
        assertThat(created.failureCount()).isZero();
        verify(mongoTemplate).insert(any(Document.class), eq("sources"));

        // Duplicate source_id -> 400
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("sources")))
                .thenReturn(new Document("source_id", "custom_rss"));
        assertThatThrownBy(() -> service.createSource(createReq, admin, "127.0.0.1"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Missing channel -> 400
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("sources"))).thenReturn(null);
        assertThatThrownBy(() -> service.createSource(
                new AdminSourceCreateRequest(
                        "custom_rss_2", "源2", "domestic", "rss", "https://example.org/rss.xml",
                        false, "missing_ch", 10, true
                ),
                admin, "127.0.0.1"
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Update source
        Document updatedDoc = new Document()
                .append("source_id", "custom_rss")
                .append("name", "已更新名称")
                .append("region", "domestic")
                .append("connector_type", "rss")
                .append("base_url", "https://example.org/v2.xml")
                .append("default_channel_key", "ai_tech")
                .append("use_proxy", false)
                .append("max_items_per_run", 30)
                .append("enabled", true)
                .append("circuit_state", "closed")
                .append("failure_count", 0);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(Document.class), eq("sources"))).thenReturn(updatedDoc);

        AdminSourceItem updated = service.updateSource(
                "custom_rss",
                new AdminSourcePatchRequest(null, "已更新名称", null, null, "https://example.org/v2.xml",
                        null, null, 30),
                admin, "127.0.0.1"
        );
        assertThat(updated.name()).isEqualTo("已更新名称");
        assertThat(updated.baseUrl()).isEqualTo("https://example.org/v2.xml");
        assertThat(updated.maxItemsPerRun()).isEqualTo(30);

        // Empty patch -> 400
        assertThatThrownBy(() -> service.updateSource(
                "custom_rss",
                new AdminSourcePatchRequest(null, null, null, null, null, null, null, null),
                admin, "127.0.0.1"
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Toggle-only update emits source.toggle audit
        service.updateSource(
                "custom_rss",
                new AdminSourcePatchRequest(false, null, null, null, null, null, null, null),
                admin, "127.0.0.1"
        );

        // Delete source
        when(mongoTemplate.remove(any(Query.class), eq("sources")))
                .thenReturn(DeleteResult.acknowledged(1L));
        AdminSourceDeletePayload deleted = service.deleteSource("custom_rss", admin, "127.0.0.1");
        assertThat(deleted.deleted()).isTrue();

        when(mongoTemplate.remove(any(Query.class), eq("sources")))
                .thenReturn(DeleteResult.acknowledged(0L));
        assertThatThrownBy(() -> service.deleteSource("missing_src", admin, "127.0.0.1"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);

        ArgumentCaptor<AdminAuditLogService.AuditEntryInput> captor =
                ArgumentCaptor.forClass(AdminAuditLogService.AuditEntryInput.class);
        verify(auditLogService, org.mockito.Mockito.times(4)).record(captor.capture());
        assertThat(captor.getAllValues().stream().map(AdminAuditLogService.AuditEntryInput::action).toList())
                .containsExactly("source.create", "source.update", "source.toggle", "source.delete");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testSourceSkipsProxyAndParsesRssResponseSafely() throws Exception {
        // Overseas proxy source -> proxy_skipped=true without HTTP call
        Document proxyDoc = new Document()
                .append("source_id", "hn_overseas")
                .append("use_proxy", true)
                .append("connector_type", "rss")
                .append("base_url", "https://news.ycombinator.com/rss");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("sources"))).thenReturn(proxyDoc);

        AdminSourceTestPayload skipped = service.testSource("hn_overseas", admin, "127.0.0.1");
        assertThat(skipped.ok()).isTrue();
        assertThat(skipped.proxySkipped()).isTrue();
        assertThat(skipped.statusCode()).isNull();
        verify(httpClient, never()).send(any(), any());
        verify(rateLimiter).checkAllowed(RateLimitPolicies.ADMIN_SOURCE_TEST, "usr_admin");

        // Domestic RSS source -> executes safe GET and estimates preview_count
        Document domesticDoc = new Document()
                .append("source_id", "ithome")
                .append("use_proxy", false)
                .append("connector_type", "rss")
                .append("base_url", "https://example.org/rss.xml");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("sources"))).thenReturn(domesticDoc);

        String rssXml = "<rss><channel><item><title>A</title></item><item><title>B</title></item></channel></rss>";
        HttpResponse<InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.headers()).thenReturn(HttpHeaders.of(
                Map.of("Content-Type", List.of("application/rss+xml; charset=utf-8")),
                (a, b) -> true
        ));
        when(response.body()).thenReturn(new ByteArrayInputStream(rssXml.getBytes(StandardCharsets.UTF_8)));
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        AdminSourceTestPayload tested = service.testSource("ithome", admin, "127.0.0.1");
        assertThat(tested.ok()).isTrue();
        assertThat(tested.proxySkipped()).isFalse();
        assertThat(tested.statusCode()).isEqualTo(200);
        assertThat(tested.previewCount()).isEqualTo(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void createAndTestXinhuaHtmlSourceValidatesTypeAndCountsArticleLinks() throws Exception {
        ChannelDocument policy = new ChannelDocument(
                "ch_pol", "policy_macro", "政策与宏观", "desc", 3, true,
                new ChannelDocument.CompliancePolicy(true, true), "1.0", Instant.now()
        );
        when(channelRepository.findByChannelKey("policy_macro")).thenReturn(Optional.of(policy));
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("sources"))).thenReturn(null);

        AdminSourceCreateRequest createReq = new AdminSourceCreateRequest(
                "xinhua_politics", "新华网时政", "domestic", "xinhua_html",
                "https://www.news.cn/politics/", false, "policy_macro", 10, true
        );
        AdminSourceItem created = service.createSource(createReq, admin, "127.0.0.1");
        assertThat(created.sourceId()).isEqualTo("xinhua_politics");
        assertThat(created.connectorType()).isEqualTo("xinhua_html");
        assertThat(created.defaultChannelKey()).isEqualTo("policy_macro");

        Document xinhuaDoc = new Document()
                .append("source_id", "xinhua_politics")
                .append("use_proxy", false)
                .append("connector_type", "xinhua_html")
                .append("base_url", "https://www.news.cn/politics/");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("sources"))).thenReturn(xinhuaDoc);

        String html = """
                <html><body>
                  <a href="https://www.news.cn/politics/20261229/abcdef123/c.html">稿件一</a>
                  <a href="/politics/20261229/xyz_99-01/c.html">稿件二</a>
                  <a href="https://www.news.cn/politics/20261229/index.htm">稿件三</a>
                  <a href="https://www.news.cn/politics/leaders/index.html">栏目页</a>
                </body></html>
                """;
        HttpResponse<InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.headers()).thenReturn(HttpHeaders.of(
                Map.of("Content-Type", List.of("text/html; charset=utf-8")),
                (a, b) -> true
        ));
        when(response.body()).thenReturn(new ByteArrayInputStream(html.getBytes(StandardCharsets.UTF_8)));
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);

        AdminSourceTestPayload tested = service.testSource("xinhua_politics", admin, "127.0.0.1");
        assertThat(tested.ok()).isTrue();
        assertThat(tested.proxySkipped()).isFalse();
        assertThat(tested.statusCode()).isEqualTo(200);
        assertThat(tested.previewCount()).isEqualTo(3);
    }

    @Test
    void channelCrudEnforcesBusinessIndustryComplianceLockAndBumpsCacheVersions() {
        ChannelDocument biz = new ChannelDocument(
                "ch_biz", "business_industry", "商业与产业", "desc", 2, true,
                new ChannelDocument.CompliancePolicy(true, true), "0.9", Instant.now()
        );
        when(channelRepository.findAll(any(Sort.class))).thenReturn(List.of(biz));
        when(channelRepository.findByChannelKey("business_industry")).thenReturn(Optional.of(biz));
        when(channelRepository.findByChannelKey("science_lab")).thenReturn(Optional.empty());
        when(channelRepository.save(any(ChannelDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.listChannels()).hasSize(1);

        // Create new channel succeeds and bumps cache versions
        AdminChannelItem created = service.createChannel(
                new AdminChannelCreateRequest(
                        "science_lab", "前沿科学", "科学动态", 6, true,
                        new AdminChannelItem.CompliancePolicyDto(true, true)
                ),
                admin, "127.0.0.1"
        );
        assertThat(created.channelKey()).isEqualTo("science_lab");
        verify(valueOps).increment(StreamTopics.CACHE_EVENTS_VER_PREFIX + "all");
        verify(valueOps).increment(StreamTopics.CACHE_EVENTS_VER_PREFIX + "science_lab");
        verify(redisTemplate).expire(StreamTopics.CACHE_EVENTS_VER_PREFIX + "science_lab", Duration.ofHours(24));

        // HARD GUARD: business_industry forbids disabling investment_advice or stock_recommendation
        assertThatThrownBy(() -> service.updateChannel(
                "business_industry",
                new AdminChannelPatchRequest(null, null, null, null,
                        new AdminChannelItem.CompliancePolicyDto(false, true)),
                admin, "127.0.0.1"
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> service.updateChannel(
                "business_industry",
                new AdminChannelPatchRequest(null, null, null, null,
                        new AdminChannelItem.CompliancePolicyDto(true, false)),
                admin, "127.0.0.1"
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Updating non-compliance metadata on business_industry succeeds
        AdminChannelItem updatedBiz = service.updateChannel(
                "business_industry",
                new AdminChannelPatchRequest("商业与产业观察", null, 2, true,
                        new AdminChannelItem.CompliancePolicyDto(true, true)),
                admin, "127.0.0.1"
        );
        assertThat(updatedBiz.displayName()).isEqualTo("商业与产业观察");
        assertThat(updatedBiz.compliancePolicy().forbidInvestmentAdvice()).isTrue();
        assertThat(updatedBiz.compliancePolicy().forbidStockRecommendation()).isTrue();

        verify(redisTemplate, never()).keys(anyString());
    }
}
