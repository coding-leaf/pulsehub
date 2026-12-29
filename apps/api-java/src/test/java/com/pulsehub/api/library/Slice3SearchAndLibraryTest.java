package com.pulsehub.api.library;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.api.dto.LibraryExportRequest;
import com.pulsehub.api.api.dto.LibraryListResponse;
import com.pulsehub.api.api.dto.LibraryPatchRequest;
import com.pulsehub.api.api.dto.LibrarySaveRequest;
import com.pulsehub.api.api.dto.LibraryStatusResponse;
import com.pulsehub.api.api.dto.RelatedEventsResponse;
import com.pulsehub.api.api.dto.SavedEventItemResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.MongoIndexInitializer;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SavedEventDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.AiRpcClient.SemanticSearchHit;
import com.pulsehub.api.messaging.AiRpcClient.SemanticSearchResult;
import com.pulsehub.api.messaging.RedisStreamPublisher;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.SavedEventRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.LibraryService;
import com.pulsehub.api.service.RelatedEventService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexDefinition;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class Slice3SearchAndLibraryTest {

    private final AuthenticatedUser user = new AuthenticatedUser("usr_1", "u@pulsehub.local", "user", "beta_free");

    @Test
    @SuppressWarnings("unchecked")
    void aiRpcClientSemanticSearchParsesHybridReplyBlockedAndFallsBackGracefully() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ListOperations<String, String> listOps = mock(ListOperations.class);
        RedisStreamPublisher publisher = mock(RedisStreamPublisher.class);
        when(redis.opsForList()).thenReturn(listOps);

        AiRpcClient client = new AiRpcClient(redis, new ObjectMapper(), publisher, Duration.ofSeconds(4));

        // 1. Valid hybrid vector response
        when(listOps.leftPop(anyString(), any(Duration.class))).thenReturn(
                "{\"ok\":true,\"data\":{\"status\":\"ok\",\"mode\":\"hybrid_vector\",\"hits\":[{\"cluster_id\":\"evt_1\",\"event_id\":\"evt_1\",\"semantic_score\":0.8421}]}}"
        );
        SemanticSearchResult ok = client.requestSemanticSearch("AI 芯片", "ai_tech", 20);
        assertThat(ok.status()).isEqualTo("ok");
        assertThat(ok.mode()).isEqualTo("hybrid_vector");
        assertThat(ok.hits()).hasSize(1);
        assertThat(ok.hits().get(0).clusterId()).isEqualTo("evt_1");
        assertThat(ok.hits().get(0).semanticScore()).isEqualTo(0.8421);

        // 2. Blocked query response
        when(listOps.leftPop(anyString(), any(Duration.class))).thenReturn(
                "{\"ok\":true,\"data\":{\"status\":\"blocked\",\"mode\":\"blocked\",\"hits\":[]}}"
        );
        SemanticSearchResult blocked = client.requestSemanticSearch("bad", null, 10);
        assertThat(blocked.mode()).isEqualTo("blocked");
        assertThat(blocked.hits()).isEmpty();

        // 3. Timeout / null reply -> graceful lexical fallback
        when(listOps.leftPop(anyString(), any(Duration.class))).thenReturn(null);
        SemanticSearchResult fallback = client.requestSemanticSearch("GPU", null, 10);
        assertThat(fallback.status()).isEqualTo("ok");
        assertThat(fallback.mode()).isEqualTo("lexical_fallback");
        assertThat(fallback.hits()).isEmpty();
    }

    @Test
    void hybridSearchFusesSemanticHitsBlocksSensitiveQueryAndAppliesFacets() {
        MongoTemplate mongo = mock(MongoTemplate.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        AiRpcClient rpc = mock(AiRpcClient.class);

        EventQueryService service = new EventQueryService(mongo, clusterRepo, eventRepo, null, rpc);

        // 1. Default sort is relevance when q present
        EventQuery qDefault = new EventQuery(null, "AI 芯片", null, 1, 20, "hybrid", "7d", "all", null, "ready");
        assertThat(qDefault.sort()).isEqualTo("relevance");
        assertThat(qDefault.hasNonDefaultFacet()).isTrue();
        assertThatThrownBy(() -> new EventQuery(null, null, "heat", 1, 20, "bad_mode", "all", "all", null, "all"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // 2. Blocked query -> Fail-Closed empty response without RPC or DB calls
        EventPageResponse blockedResp = service.listEvents(new EventQuery(null, "台.独", null, 1, 20));
        assertThat(blockedResp.items()).isEmpty();
        assertThat(blockedResp.total()).isZero();
        assertThat(blockedResp.searchMeta()).isNotNull();
        assertThat(blockedResp.searchMeta().queryBlocked()).isTrue();
        verifyNoInteractions(rpc);

        // 3. Hybrid vector fusion + domestic region facet
        Instant now = Instant.now();
        when(mongo.find(any(Query.class), eq(Document.class), eq("sources")))
                .thenReturn(List.of(new Document("name", "新华社")));
        when(rpc.requestSemanticSearch("算力突破", "ai_tech", 40)).thenReturn(new SemanticSearchResult(
                "ok", "hybrid_vector",
                List.of(new SemanticSearchHit("evt_sem", "evt_sem", 0.89))
        ));
        EventClusterDocument semCluster = cluster("evt_sem", "ai_tech", "国产 GPU 集群落地", List.of("新华社"), List.of(0.5, 0.5), 80.0, "passed", "ready", now);
        EventClusterDocument kwCluster = cluster("evt_kw", "ai_tech", "算力突破带来成本下降", List.of("新华社"), List.of(0.1, 0.9), 70.0, "passed", "ready", now);
        EventClusterDocument blockedCluster = cluster("evt_blk", "ai_tech", "包含法輪功词", List.of("新华社"), List.of(0.9, 0.1), 99.0, "passed", "ready", now);
        when(mongo.find(any(Query.class), eq(Document.class), eq("events"))).thenReturn(List.of());
        when(mongo.find(any(Query.class), eq(EventClusterDocument.class))).thenReturn(List.of(kwCluster, semCluster, blockedCluster));
        when(eventRepo.findByClusterIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(
                event("evt_sem", "ai_tech", "国产 GPU 集群落地", "摘要", "passed", 80.0, now),
                event("evt_kw", "ai_tech", "算力突破带来成本下降", "摘要", "passed", 70.0, now)
        ));

        EventPageResponse hybrid = service.listEvents(
                new EventQuery("ai_tech", "算力突破", "relevance", 1, 20, "hybrid", "7d", "domestic", null, "ready")
        );
        assertThat(hybrid.searchMeta()).isNotNull();
        assertThat(hybrid.searchMeta().mode()).isEqualTo("hybrid_vector");
        assertThat(hybrid.searchMeta().queryBlocked()).isFalse();
        assertThat(hybrid.items()).extracting("eventId").containsExactly("evt_sem", "evt_kw");
        assertThat(hybrid.total()).isEqualTo(2L);

        // 4. Region with zero sources short-circuits to empty
        when(mongo.find(any(Query.class), eq(Document.class), eq("sources"))).thenReturn(List.of());
        EventPageResponse emptyRegion = service.listEvents(
                new EventQuery(null, null, "heat", 1, 20, "hybrid", "all", "overseas", null, "all")
        );
        assertThat(emptyRegion.items()).isEmpty();
        assertThat(emptyRegion.total()).isZero();
    }

    @Test
    void relatedEventsUsesVectorCosineAndLexicalFallbackWithFailClosedFiltering() {
        MongoTemplate mongo = mock(MongoTemplate.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        RelatedEventService service = new RelatedEventService(mongo, clusterRepo, eventRepo, (com.pulsehub.api.service.ComplianceLexiconService) null);

        Instant now = Instant.now();
        EventClusterDocument target = cluster("evt_t", "ai_tech", "DeepSeek 开源大模型", List.of("量子位"), List.of(1.0, 0.0), 90.0, "passed", "ready", now);
        when(clusterRepo.findByClusterId("evt_t")).thenReturn(Optional.of(target));
        when(eventRepo.findByEventIdAndSafetyStatus("evt_t", "passed"))
                .thenReturn(Optional.of(event("evt_t", "ai_tech", "DeepSeek 开源大模型", "推理性能提升", "passed", 90.0, now)));

        EventClusterDocument highVec = cluster("evt_v1", "ai_tech", "习近平主席谈人工智能", List.of("新华社"), List.of(0.95, 0.1), 85.0, "passed", "ready", now);
        EventClusterDocument sameChLowCos = cluster("evt_sc_low", "ai_tech", "咖啡机销量同比变动", List.of("36氪"), List.of(0.01, 0.99995), 88.0, "passed", "ready", now);
        EventClusterDocument sameChNoVec = cluster("evt_sc_novec", "ai_tech", "南美农业补贴预算", List.of("36氪"), List.of(), 87.0, "passed", "ready", now);
        EventClusterDocument lowVec = cluster("evt_v2", "business_industry", "新能源车销量", List.of("财联社"), List.of(0.0, 1.0), 80.0, "passed", "ready", now);
        EventClusterDocument badVec = cluster("evt_bad", "ai_tech", "台.独内容混入", List.of("X"), List.of(0.99, 0.0), 99.0, "passed", "ready", now);
        EventClusterDocument pendingVec = cluster("evt_pend", "ai_tech", "待审核", List.of("X"), List.of(0.99, 0.0), 99.0, "pending", "ready", now);

        when(mongo.find(any(Query.class), eq(EventClusterDocument.class)))
                .thenReturn(List.of(highVec, sameChLowCos, sameChNoVec, lowVec, badVec, pendingVec));
        when(eventRepo.findByClusterIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(
                event("evt_v1", "ai_tech", "习近平主席谈人工智能", "摘要", "passed", 85.0, now),
                event("evt_sc_low", "ai_tech", "咖啡机销量同比变动", "家电消费趋势", "passed", 88.0, now),
                event("evt_sc_novec", "ai_tech", "南美农业补贴预算", "大豆出口变化", "passed", 87.0, now),
                event("evt_v2", "business_industry", "新能源车销量", "摘要", "passed", 80.0, now)
        ));

        RelatedEventsResponse resp = service.findRelatedEvents("evt_t", 6);
        assertThat(resp.items()).hasSize(1);
        assertThat(resp.items().get(0).eventId()).isEqualTo("evt_v1");
        assertThat(resp.items().get(0).title()).doesNotContain("习近平").contains("国家领导人");
        assertThat(resp.items().get(0).similarityScore()).isGreaterThan(0.70);
        assertThat(resp.items().get(0).relationReason()).isEqualTo("高度相似事件脉络");

        // Blocked target -> 404 EVENT_NOT_FOUND
        EventClusterDocument blockedTarget = cluster("evt_blk", "ai_tech", "封禁事件", List.of("X"), List.of(), 50.0, "blocked", "blocked", now);
        when(clusterRepo.findByClusterId("evt_blk")).thenReturn(Optional.of(blockedTarget));
        assertThatThrownBy(() -> service.findRelatedEvents("evt_blk", 6))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);
    }

    @Test
    void libraryCrudModerationFailClosedJoinExportAndIndexesWork() {
        SavedEventRepository savedRepo = mock(SavedEventRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        QuotaService quota = mock(QuotaService.class);

        LibraryService service = new LibraryService(savedRepo, eventRepo, clusterRepo, quota, null);
        Instant now = Instant.now();

        EventDocument okEvent = new EventDocument(
                null, "evt_1", "evt_1", "ai_tech", "习近平主席关注算力发展", "国产芯片实现新突破 [A1-S1]。", null,
                List.of(new EventDocument.KeyMetric("算力规模", "100 EFLOPS", "国内智算中心", "A1-S1")),
                List.of(), List.of(),
                List.of(new EventDocument.Citation("A1-S1", "art_1", "https://example.com/1", "新华社", "报道1", "摘录1", "evt_1")),
                List.of("新华社"), 1, 1, "passed", true, 88.0, now, now, "1.0"
        );
        when(eventRepo.findByEventIdAndSafetyStatus("evt_1", "passed")).thenReturn(Optional.of(okEvent));
        when(clusterRepo.findByClusterId("evt_1")).thenReturn(Optional.empty());

        // Moderation rejects blocked folder/tags/notes
        assertThatThrownBy(() -> service.saveItem("usr_1", new LibrarySaveRequest("evt_1", "台.独分组", List.of(), "ok", false)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        assertThatThrownBy(() -> service.saveItem("usr_1", new LibrarySaveRequest("evt_1", "重点跟踪", List.of("法輪功"), "ok", false)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);
        assertThatThrownBy(() -> service.saveItem("usr_1", new LibrarySaveRequest("evt_1", "重点跟踪", List.of(), "含刷单兼职日结", false)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // Save valid item (idempotent create)
        when(savedRepo.findByUserIdAndEventId("usr_1", "evt_1")).thenReturn(Optional.empty());
        when(savedRepo.save(any(SavedEventDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        SavedEventItemResponse saved = service.saveItem("usr_1", new LibrarySaveRequest("evt_1", "AI专题", List.of("算力", "GPU"), "重要参考", true));
        assertThat(saved.savedId()).startsWith("sav_").hasSize(16);
        assertThat(saved.folder()).isEqualTo("AI专题");
        assertThat(saved.pinned()).isTrue();
        assertThat(saved.event().title()).doesNotContain("习近平").contains("国家领导人");

        // Rejects saving unpassed/missing event
        when(eventRepo.findByEventIdAndSafetyStatus("evt_miss", "passed")).thenReturn(Optional.empty());
        when(clusterRepo.findByClusterId("evt_miss")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.saveItem("usr_1", new LibrarySaveRequest("evt_miss", null, null, null, false)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);

        // List library automatically hides newly blocked events (Fail-Closed!)
        SavedEventDocument docOk = new SavedEventDocument("1", saved.savedId(), "usr_1", "evt_1", "evt_1", "AI专题", List.of("算力", "GPU"), "重要参考", true, now, now, "1.0");
        SavedEventDocument docBlocked = new SavedEventDocument("2", "sav_blocked0001", "usr_1", "evt_blocked", "evt_blocked", "AI专题", List.of(), "旧批注", false, now, now, "1.0");
        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1")).thenReturn(List.of(docOk, docBlocked));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(okEvent));
        when(clusterRepo.findByClusterIdIn(anyCollection())).thenReturn(List.of());

        LibraryListResponse list = service.listLibrary("usr_1", null, null, "算力", true, 1, 20);
        assertThat(list.total()).isEqualTo(1L);
        assertThat(list.items()).hasSize(1);
        assertThat(list.items().get(0).event().title()).doesNotContain("习近平").contains("国家领导人");
        assertThat(list.folders()).extracting("name").containsExactly("AI专题");
        assertThat(list.allTags()).containsExactly("GPU", "算力");

        // Status lookup
        when(savedRepo.findByUserIdAndEventIdIn("usr_1", List.of("evt_1", "evt_2"))).thenReturn(List.of(docOk));
        LibraryStatusResponse status = service.getStatus("usr_1", List.of("evt_1", "evt_2"));
        assertThat(status.savedEventIds()).containsExactly("evt_1");

        // Patch item
        when(savedRepo.findBySavedIdAndUserId(saved.savedId(), "usr_1")).thenReturn(Optional.of(docOk));
        SavedEventItemResponse patched = service.updateItem("usr_1", saved.savedId(), new LibraryPatchRequest("新分组", List.of("芯片"), "更新批注", false));
        assertThat(patched.folder()).isEqualTo("新分组");
        assertThat(patched.note()).isEqualTo("更新批注");

        // Export Markdown consumes EXPORTS quota and includes citations, note, and compliance disclaimer
        String md = service.exportMarkdown(user, new LibraryExportRequest(List.of(saved.savedId(), "sav_blocked0001"), null, "AI 算力专题简报"));
        verify(quota).consume("usr_1", "beta_free", QuotaMetric.EXPORTS);
        assertThat(md)
                .contains("# AI 算力专题简报")
                .contains("国家领导人关注算力发展")
                .doesNotContain("习近平")
                .contains("100 EFLOPS")
                .contains("重要参考")
                .contains("https://example.com/1")
                .contains("仅供参考，不构成投资建议")
                .doesNotContain("evt_blocked");

        // Delete
        service.deleteBySavedId("usr_1", saved.savedId());
        verify(savedRepo).delete(docOk);
        when(savedRepo.findByUserIdAndEventId("usr_1", "evt_1")).thenReturn(Optional.of(docOk));
        service.deleteByEventId("usr_1", "evt_1");
        verify(savedRepo, never()).delete(docBlocked);

        // MongoIndexInitializer creates saved_events indexes
        MongoTemplate idxMongo = mock(MongoTemplate.class);
        IndexOperations genericOps = mock(IndexOperations.class);
        IndexOperations savedOps = mock(IndexOperations.class);
        when(idxMongo.indexOps(any(String.class))).thenReturn(genericOps);
        when(idxMongo.indexOps("saved_events")).thenReturn(savedOps);
        new MongoIndexInitializer(idxMongo).ensureIndexes();
        ArgumentCaptor<IndexDefinition> idxCaptor = ArgumentCaptor.forClass(IndexDefinition.class);
        verify(savedOps, org.mockito.Mockito.atLeastOnce()).ensureIndex(idxCaptor.capture());
        Set<String> names = idxCaptor.getAllValues().stream()
                .map(def -> def.getIndexOptions().getString("name"))
                .collect(Collectors.toSet());
        assertThat(names).containsExactlyInAnyOrder("uk_saved_id", "uk_user_event", "idx_user_folder_updated");
    }

    @Test
    void exportMarkdownGroupsMixedFoldersAndKeepsFlatSingleOrTitledExports() {
        SavedEventRepository savedRepo = mock(SavedEventRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        QuotaService quota = mock(QuotaService.class);
        LibraryService service = new LibraryService(savedRepo, eventRepo, clusterRepo, quota, null);
        Instant now = Instant.now();

        SavedEventDocument docAi1 = new SavedEventDocument("1", "sav_ai1", "usr_1", "evt_ai1", "evt_ai1", "AI专题", List.of("GPU"), "", true, now, now, "1.0");
        SavedEventDocument docMacro = new SavedEventDocument("2", "sav_m1", "usr_1", "evt_m1", "evt_m1", "宏观观察", List.of("利率"), "", false, now, now, "1.0");
        SavedEventDocument docAi2 = new SavedEventDocument("3", "sav_ai2", "usr_1", "evt_ai2", "evt_ai2", "AI专题", List.of(), "", false, now, now, "1.0");

        EventDocument evAi1 = event("evt_ai1", "ai_tech", "国产GPU集群落地", "摘要1", "passed", 85.0, now);
        EventDocument evMacro = event("evt_m1", "policy_macro", "美联储维持基准利率不变", "摘要2", "passed", 80.0, now);
        EventDocument evAi2 = event("evt_ai2", "ai_tech", "开源推理模型发布", "摘要3", "passed", 82.0, now);

        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(evAi1, evMacro, evAi2));
        when(clusterRepo.findByClusterIdIn(anyCollection())).thenReturn(List.of());

        // 1. Mixed folders without folder filter or explicit title -> grouped anthology format
        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1"))
                .thenReturn(List.of(docAi1, docMacro, docAi2));
        String mixedMd = service.exportMarkdown(user, new LibraryExportRequest(List.of(), null, null));
        assertThat(mixedMd)
                .contains("# PulseHub 个人情报库汇编")
                .doesNotContain("PulseHub 个人情报库专题简报")
                .contains("## 分组：AI专题")
                .contains("### 1. 国产GPU集群落地")
                .contains("### 2. 开源推理模型发布")
                .contains("## 分组：宏观观察")
                .contains("### 1. 美联储维持基准利率不变");
        assertThat(mixedMd.indexOf("## 分组：AI专题")).isLessThan(mixedMd.indexOf("## 分组：宏观观察"));

        // 2. Explicit title with mixed folders -> keeps flat format
        String titledMd = service.exportMarkdown(user, new LibraryExportRequest(List.of(), null, "跨主题阅读摘录"));
        assertThat(titledMd)
                .contains("# 跨主题阅读摘录")
                .contains("## 1. 国产GPU集群落地")
                .doesNotContain("## 分组：")
                .doesNotContain("### 1.");

        // 3. Single folder without explicit title -> keeps flat topic-brief format
        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1"))
                .thenReturn(List.of(docAi1, docAi2));
        String singleMd = service.exportMarkdown(user, new LibraryExportRequest(List.of(), null, null));
        assertThat(singleMd)
                .contains("# PulseHub 个人情报库专题简报")
                .contains("## 1. 国产GPU集群落地")
                .contains("## 2. 开源推理模型发布")
                .doesNotContain("## 分组：")
                .doesNotContain("### 1.");
    }

    private static EventClusterDocument cluster(
            String id,
            String channelKey,
            String title,
            List<String> sources,
            List<Double> vector,
            double heat,
            String safety,
            String summaryStatus,
            Instant ts
    ) {
        return new EventClusterDocument(
                null, id, channelKey, title, null, 1, sources.size(), List.of("s1"), sources,
                List.of("a1"), vector, heat, safety, null, summaryStatus, ts, ts, ts, "1.0"
        );
    }

    private static EventDocument event(
            String id,
            String channelKey,
            String title,
            String summary,
            String safety,
            double heat,
            Instant ts
    ) {
        return new EventDocument(
                null, id, id, channelKey, title, summary, null,
                List.of(), List.of(), List.of(), List.of(), List.of("新华社"),
                1, 1, safety, true, heat, ts, ts, "1.0"
        );
    }
}
