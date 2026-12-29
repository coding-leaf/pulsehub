package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.CohesionDtos.CohesionCheckRequest;
import com.pulsehub.api.api.dto.CohesionDtos.CohesionCheckResponse;
import com.pulsehub.api.api.dto.CohesionDtos.LibraryGroupsResponse;
import com.pulsehub.api.api.dto.CohesionDtos.LibrarySuggestionsResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SavedEventDocument;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.SavedEventRepository;
import com.pulsehub.api.service.EventCohesionScorer.CandidateFeatures;
import com.pulsehub.api.service.EventCohesionScorer.CandidateInput;
import com.pulsehub.api.service.EventCohesionScorer.PairScore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class EventCohesionServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");

    @Test
    void scorerRejectsSameChannelLowCosineAndZeroOverlap() {
        CandidateFeatures a = EventCohesionScorer.featuresOf(new CandidateInput(
                "evt_1", "policy_macro", "美联储维持基准利率不变", "货币政策声明摘要",
                List.of(1.0, 0.0), null
        ));
        CandidateFeatures b = EventCohesionScorer.featuresOf(new CandidateInput(
                "evt_2", "policy_macro", "日本央行调整购债规模", "长期国债收益率波动",
                List.of(0.01, 0.99995), null
        ));

        PairScore pair = EventCohesionScorer.scorePair(a, b);
        assertThat(pair.related()).isFalse();
        assertThat(pair.similarity()).isLessThan(0.10);
        assertThat(pair.sharedKeywords()).isEmpty();
        assertThat(pair.reason()).isNull();
    }

    @Test
    void scorerRejectsSameChannelWithoutVectorsAndZeroOverlap() {
        CandidateFeatures a = EventCohesionScorer.featuresOf(new CandidateInput(
                "evt_1", "policy_macro", "欧盟拟征收碳边境调节税", "钢铁与铝业出口成本上升",
                List.of(), null
        ));
        CandidateFeatures b = EventCohesionScorer.featuresOf(new CandidateInput(
                "evt_2", "policy_macro", "巴西下调农业补贴预算", "咖啡豆与大豆种植面积变动",
                List.of(), null
        ));

        PairScore pair = EventCohesionScorer.scorePair(a, b);
        assertThat(pair.related()).isFalse();
        assertThat(pair.similarity()).isEqualTo(0.0);
        assertThat(pair.sharedKeywords()).isEmpty();
        assertThat(pair.reason()).isNull();
    }

    @Test
    void fiveUnrelatedPolicyEventsProduceZeroGroupsAndFiveOutliers() {
        SavedEventRepository savedRepo = mock(SavedEventRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        EventCohesionService service = new EventCohesionService(
                savedRepo, eventRepo, clusterRepo, (ComplianceLexiconService) null
        );

        List<EventDocument> events = List.of(
                event("evt_1", "policy_macro", "美联储维持基准利率不变", "点阵图暗示审慎观察", 80.0),
                event("evt_2", "policy_macro", "欧盟推进数字服务法案审查", "大型社交平台透明度合规", 75.0),
                event("evt_3", "policy_macro", "印度修订半导体补贴细则", "晶圆厂用地审批周期缩短", 70.0),
                event("evt_4", "policy_macro", "巴西调整农业出口关税框架", "大豆与咖啡供应链受关注", 65.0),
                event("evt_5", "policy_macro", "澳大利亚发布海洋风电规划", "东海岸并网容量目标上调", 60.0)
        );
        List<EventClusterDocument> clusters = List.of(
                cluster("evt_1", "policy_macro", "美联储维持基准利率不变", List.of(1.0, 0.0, 0.0, 0.0, 0.0), "passed", 80.0),
                cluster("evt_2", "policy_macro", "欧盟推进数字服务法案审查", List.of(0.0, 1.0, 0.0, 0.0, 0.0), "passed", 75.0),
                cluster("evt_3", "policy_macro", "印度修订半导体补贴细则", List.of(0.0, 0.0, 1.0, 0.0, 0.0), "passed", 70.0),
                cluster("evt_4", "policy_macro", "巴西调整农业出口关税框架", List.of(0.0, 0.0, 0.0, 1.0, 0.0), "passed", 65.0),
                cluster("evt_5", "policy_macro", "澳大利亚发布海洋风电规划", List.of(0.0, 0.0, 0.0, 0.0, 1.0), "passed", 60.0)
        );
        List<SavedEventDocument> saved = List.of(
                saved("sav_1", "usr_1", "evt_1", "默认收藏", List.of()),
                saved("sav_2", "usr_1", "evt_2", "默认收藏", List.of()),
                saved("sav_3", "usr_1", "evt_3", "默认收藏", List.of()),
                saved("sav_4", "usr_1", "evt_4", "默认收藏", List.of()),
                saved("sav_5", "usr_1", "evt_5", "默认收藏", List.of())
        );

        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1")).thenReturn(saved);
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(events);
        when(clusterRepo.findByClusterIdIn(anyCollection())).thenReturn(clusters);

        LibraryGroupsResponse groupsResp = service.listLibraryGroups("usr_1", null);
        assertThat(groupsResp.groups()).isEmpty();
        assertThat(groupsResp.outliers()).hasSize(5);
        assertThat(groupsResp.summary().totalEvents()).isEqualTo(5);
        assertThat(groupsResp.summary().groupedEvents()).isEqualTo(0);
        assertThat(groupsResp.summary().groupCount()).isEqualTo(0);
        assertThat(groupsResp.summary().outlierCount()).isEqualTo(5);

        CohesionCheckResponse checkResp = service.checkCohesion(
                new CohesionCheckRequest(List.of("evt_1", "evt_2", "evt_3", "evt_4", "evt_5"))
        );
        assertThat(checkResp.cohesionLevel()).isEqualTo("low");
        assertThat(checkResp.cohesionScore()).isEqualTo(0.0);
        assertThat(checkResp.groups()).isEmpty();
        assertThat(checkResp.outlierEventIds()).containsExactly("evt_1", "evt_2", "evt_3", "evt_4", "evt_5");
        assertThat(checkResp.skippedCount()).isEqualTo(0);
        assertThat(checkResp.warning()).isNotBlank();
    }

    @Test
    void cohesionCheckCoversSingleHighPartialLowSkippedAndNoPassedEvents() {
        SavedEventRepository savedRepo = mock(SavedEventRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        EventCohesionService service = new EventCohesionService(
                savedRepo, eventRepo, clusterRepo, (ComplianceLexiconService) null
        );

        EventDocument e1 = event("evt_1", "ai_tech", "习近平主席考察国产算力中心", "国产GPU集群加速训练大模型", 90.0);
        EventDocument e2 = event("evt_2", "ai_tech", "国产GPU集群实现万卡互联", "大模型算力成本显著下降", 85.0);
        EventDocument e3 = event("evt_3", "business_industry", "咖啡豆期货受干旱影响上涨", "南美产区减产预期升温", 70.0);
        EventDocument eBlocked = event("evt_blk", "ai_tech", "台.独机密标题不应泄露", "敏感内容", 99.0);

        EventClusterDocument c1 = cluster("evt_1", "ai_tech", e1.title(), List.of(0.95, 0.05), "passed", 90.0);
        EventClusterDocument c2 = cluster("evt_2", "ai_tech", e2.title(), List.of(0.92, 0.08), "passed", 85.0);
        EventClusterDocument c3 = cluster("evt_3", "business_industry", e3.title(), List.of(0.0, 1.0), "passed", 70.0);
        EventClusterDocument cBlocked = cluster("evt_blk", "ai_tech", eBlocked.title(), List.of(0.99, 0.01), "blocked", 99.0);
        EventClusterDocument cPending = cluster("evt_pend", "ai_tech", "待审机密标题不应泄露", List.of(0.99, 0.01), "pending", 99.0);

        // Single (with deduplication and skipped blocked/pending/missing)
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(e1, eBlocked));
        when(clusterRepo.findByClusterIdIn(anyCollection()))
                .thenReturn(List.of(c1, cBlocked, cPending));

        CohesionCheckResponse single = service.checkCohesion(
                new CohesionCheckRequest(List.of("evt_1", "evt_1", "evt_blk", "evt_pend", "evt_missing"))
        );
        assertThat(single.cohesionLevel()).isEqualTo("single");
        assertThat(single.cohesionScore()).isEqualTo(1.0);
        assertThat(single.groups()).isEmpty();
        assertThat(single.outlierEventIds()).containsExactly("evt_1");
        assertThat(single.skippedCount()).isEqualTo(3);
        assertThat(single.warning()).isNull();
        assertThat(single.toString()).doesNotContain("台.独").doesNotContain("机密标题");

        // High (two closely related AI/GPU events)
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(e1, e2));
        when(clusterRepo.findByClusterIdIn(anyCollection()))
                .thenReturn(List.of(c1, c2));

        CohesionCheckResponse high = service.checkCohesion(
                new CohesionCheckRequest(List.of("evt_1", "evt_2"))
        );
        assertThat(high.cohesionLevel()).isEqualTo("high");
        assertThat(high.cohesionScore()).isGreaterThanOrEqualTo(0.95);
        assertThat(high.groups()).hasSize(1);
        assertThat(high.groups().get(0).groupId()).isEqualTo("grp_1");
        assertThat(high.groups().get(0).eventIds()).containsExactly("evt_1", "evt_2");
        assertThat(high.groups().get(0).sharedKeywords()).isNotEmpty();
        assertThat(high.groups().get(0).suggestedLabel()).doesNotContain("习近平");
        assertThat(high.outlierEventIds()).isEmpty();
        assertThat(high.warning()).isNull();

        // Partial (one related pair + one unrelated outlier)
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(e1, e2, e3));
        when(clusterRepo.findByClusterIdIn(anyCollection()))
                .thenReturn(List.of(c1, c2, c3));

        CohesionCheckResponse partial = service.checkCohesion(
                new CohesionCheckRequest(List.of("evt_1", "evt_2", "evt_3"))
        );
        assertThat(partial.cohesionLevel()).isEqualTo("partial");
        assertThat(partial.groups()).hasSize(1);
        assertThat(partial.groups().get(0).eventIds()).containsExactly("evt_1", "evt_2");
        assertThat(partial.outlierEventIds()).containsExactly("evt_3");
        assertThat(partial.warning()).isNotBlank();

        // All blocked/missing -> NO_PASSED_EVENTS
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(eBlocked));
        when(clusterRepo.findByClusterIdIn(anyCollection()))
                .thenReturn(List.of(cBlocked, cPending));

        assertThatThrownBy(() -> service.checkCohesion(new CohesionCheckRequest(List.of("evt_blk", "evt_pend"))))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NO_PASSED_EVENTS);

        // Over 12 IDs -> BAD_REQUEST
        List<String> tooMany = List.of(
                "e1", "e2", "e3", "e4", "e5", "e6", "e7", "e8", "e9", "e10", "e11", "e12", "e13"
        );
        assertThatThrownBy(() -> service.checkCohesion(new CohesionCheckRequest(tooMany)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void libraryGroupsSanitizesLeaderNamesAndHidesBlockedItems() {
        SavedEventRepository savedRepo = mock(SavedEventRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        EventCohesionService service = new EventCohesionService(
                savedRepo, eventRepo, clusterRepo, (ComplianceLexiconService) null
        );

        EventDocument e1 = event("evt_1", "ai_tech", "习近平主席谈国产GPU生态", "大模型推理框架加速迭代", 90.0);
        EventDocument e2 = event("evt_2", "ai_tech", "国产GPU厂商发布推理芯片", "大模型推理性能提升", 86.0);
        EventDocument eBlocked = event("evt_blk", "ai_tech", "法輪功违规新闻", "不应出现", 95.0);

        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1")).thenReturn(List.of(
                saved("sav_1", "usr_1", "evt_1", "AI专题", List.of("芯片")),
                saved("sav_2", "usr_1", "evt_2", "AI专题", List.of()),
                saved("sav_blk", "usr_1", "evt_blk", "AI专题", List.of())
        ));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(e1, e2, eBlocked));
        when(clusterRepo.findByClusterIdIn(anyCollection())).thenReturn(List.of(
                cluster("evt_1", "ai_tech", e1.title(), List.of(0.96, 0.04), "passed", 90.0),
                cluster("evt_2", "ai_tech", e2.title(), List.of(0.93, 0.07), "passed", 86.0),
                cluster("evt_blk", "ai_tech", eBlocked.title(), List.of(0.99, 0.01), "passed", 95.0)
        ));

        LibraryGroupsResponse resp = service.listLibraryGroups("usr_1", "AI专题");
        assertThat(resp.summary().totalEvents()).isEqualTo(2);
        assertThat(resp.summary().groupedEvents()).isEqualTo(2);
        assertThat(resp.summary().groupCount()).isEqualTo(1);
        assertThat(resp.summary().outlierCount()).isEqualTo(0);
        assertThat(resp.groups().get(0).items())
                .extracting("title")
                .allSatisfy(t -> assertThat(String.valueOf(t)).doesNotContain("习近平"));
        assertThat(resp.groups().get(0).items().get(0).suggestedTags()).isNotEmpty().hasSizeLessThanOrEqualTo(5);
        assertThat(resp.groups().get(0).sharedKeywords()).isNotEmpty();
        assertThat(resp.groups().get(0).avgSimilarity()).isGreaterThan(0.90);
    }

    @Test
    void suggestionsMatchesBestNonDefaultFolderReturnsNullWhenUnrelatedAndRejectsBlockedTarget() {
        SavedEventRepository savedRepo = mock(SavedEventRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        EventCohesionService service = new EventCohesionService(
                savedRepo, eventRepo, clusterRepo, (ComplianceLexiconService) null
        );

        EventDocument targetAi = event("evt_target", "ai_tech", "DeepSeek发布新一代推理模型", "开源权重与GPU部署优化", 92.0);
        EventClusterDocument clusterTargetAi = cluster("evt_target", "ai_tech", targetAi.title(), List.of(0.95, 0.05, 0.0), "passed", 92.0);
        EventDocument savedAi = event("evt_ai", "ai_tech", "国产GPU集群加速开源大模型推理", "降低企业部署成本", 88.0);
        EventClusterDocument clusterSavedAi = cluster("evt_ai", "ai_tech", savedAi.title(), List.of(0.92, 0.08, 0.0), "passed", 88.0);
        EventDocument savedMacro = event("evt_macro", "policy_macro", "美联储维持基准利率不变", "关注通胀指标", 80.0);
        EventClusterDocument clusterSavedMacro = cluster("evt_macro", "policy_macro", savedMacro.title(), List.of(0.0, 0.0, 1.0), "passed", 80.0);

        when(eventRepo.findByEventIdAndSafetyStatus("evt_target", "passed")).thenReturn(Optional.of(targetAi));
        when(clusterRepo.findByClusterId("evt_target")).thenReturn(Optional.of(clusterTargetAi));
        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1")).thenReturn(List.of(
                saved("sav_def", "usr_1", "evt_ai_def", "默认收藏", List.of()),
                saved("sav_ai", "usr_1", "evt_ai", "AI算力跟踪", List.of("GPU")),
                saved("sav_m", "usr_1", "evt_macro", "宏观观察", List.of("利率"))
        ));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of(savedAi, savedMacro));
        when(clusterRepo.findByClusterIdIn(anyCollection()))
                .thenReturn(List.of(clusterSavedAi, clusterSavedMacro));

        LibrarySuggestionsResponse matched = service.suggestForEvent("usr_1", "evt_target");
        assertThat(matched.eventId()).isEqualTo("evt_target");
        assertThat(matched.suggestedFolder()).isEqualTo("AI算力跟踪");
        assertThat(matched.suggestedFolderReason()).isNotBlank();
        assertThat(matched.suggestedTags()).isNotEmpty().hasSizeLessThanOrEqualTo(5);

        // Unrelated target -> suggested_folder is null (no guessing)
        EventDocument targetCoffee = event("evt_coffee", "business_industry", "咖啡豆产区遭遇异常霜冻", "南美烘焙商调整采购", 60.0);
        EventClusterDocument clusterCoffee = cluster("evt_coffee", "business_industry", targetCoffee.title(), List.of(0.0, 1.0, 0.0), "passed", 60.0);
        when(eventRepo.findByEventIdAndSafetyStatus("evt_coffee", "passed")).thenReturn(Optional.of(targetCoffee));
        when(clusterRepo.findByClusterId("evt_coffee")).thenReturn(Optional.of(clusterCoffee));

        LibrarySuggestionsResponse unmatched = service.suggestForEvent("usr_1", "evt_coffee");
        assertThat(unmatched.suggestedFolder()).isNull();
        assertThat(unmatched.suggestedFolderReason()).isNull();
        assertThat(unmatched.suggestedTags()).isNotEmpty();

        // Blocked target -> 404 EVENT_NOT_FOUND
        EventClusterDocument blockedTarget = cluster("evt_blk", "ai_tech", "违规标题", List.of(0.9, 0.1), "blocked", 50.0);
        when(eventRepo.findByEventIdAndSafetyStatus("evt_blk", "passed")).thenReturn(Optional.empty());
        when(clusterRepo.findByClusterId("evt_blk")).thenReturn(Optional.of(blockedTarget));
        assertThatThrownBy(() -> service.suggestForEvent("usr_1", "evt_blk"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);
    }

    @Test
    void leaderNameTokensAreFilteredOutBeforeSanitizationAndNegativeCosineIsDivergent() {
        EventDocument e1 = event("evt_l1", "policy_macro", "习近平会见外宾谈算力合作", "国产GPU集群建设", 90.0);
        EventDocument e2 = event("evt_l2", "policy_macro", "习近平出席峰会谈算力合作", "国产GPU集群落地", 88.0);

        List<String> tags = EventCohesionScorer.deriveSuggestedTags(e1, 5);
        assertThat(tags)
                .noneMatch(t -> t.contains("习近平"))
                .noneMatch(t -> t.contains("国家领导人"));

        CandidateFeatures f1 = EventCohesionScorer.featuresOf(new CandidateInput(
                "evt_l1", "policy_macro", e1.title(), e1.summaryLead(), List.of(0.95, 0.05), e1
        ));
        CandidateFeatures f2 = EventCohesionScorer.featuresOf(new CandidateInput(
                "evt_l2", "policy_macro", e2.title(), e2.summaryLead(), List.of(0.92, 0.08), e2
        ));
        assertThat(f1.tokens()).noneMatch(t -> t.contains("习近平") || t.contains("国家领导人"));
        EventCohesionScorer.ClusterResult clustered = EventCohesionScorer.cluster(List.of(f1, f2));
        assertThat(clustered.groups()).hasSize(1);
        assertThat(clustered.groups().get(0).sharedKeywords())
                .noneMatch(t -> t.contains("习近平"))
                .noneMatch(t -> t.contains("国家领导人"));

        // Negative/divergent cosine with overlapping keywords must NOT fall through to keyword overlap.
        CandidateFeatures negA = EventCohesionScorer.featuresOf(new CandidateInput(
                "evt_n1", "ai_tech", "国产GPU集群加速训练大模型", "算力成本优化", List.of(1.0, 0.0), null
        ));
        CandidateFeatures negB = EventCohesionScorer.featuresOf(new CandidateInput(
                "evt_n2", "ai_tech", "国产GPU集群加速训练大模型", "算力成本优化", List.of(-1.0, 0.0), null
        ));
        PairScore negScore = EventCohesionScorer.scorePair(negA, negB);
        assertThat(negScore.related()).isFalse();
        assertThat(negScore.similarity()).isEqualTo(0.0);
        assertThat(negScore.reason()).isNull();
    }

    @Test
    void listLibraryGroupsFailsClosedWhenSavedClusterIdPointsToBlockedCluster() {
        SavedEventRepository savedRepo = mock(SavedEventRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        EventCohesionService service = new EventCohesionService(
                savedRepo, eventRepo, clusterRepo, (ComplianceLexiconService) null
        );

        SavedEventDocument docWithDiffCluster = new SavedEventDocument(
                null, "sav_diff", "usr_1", "evt_only_saved", "cls_blocked",
                "默认收藏", List.of(), "", false, NOW, NOW, "1.0"
        );
        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1"))
                .thenReturn(List.of(docWithDiffCluster));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed")))
                .thenReturn(List.of());
        when(clusterRepo.findByClusterIdIn(anyCollection()))
                .thenReturn(List.of(cluster("cls_blocked", "ai_tech", "不应泄露", List.of(0.9, 0.1), "blocked", 50.0)));

        LibraryGroupsResponse resp = service.listLibraryGroups("usr_1", null);
        assertThat(resp.groups()).isEmpty();
        assertThat(resp.outliers()).isEmpty();
        assertThat(resp.summary().totalEvents()).isEqualTo(0);
    }

    private static EventDocument event(String id, String channelKey, String title, String summary, double heat) {
        return new EventDocument(
                null, id, id, channelKey, title, summary, null,
                List.of(), List.of(), List.of(), List.of(), List.of("新华社"),
                1, 1, "passed", true, heat, NOW, NOW, "1.0"
        );
    }

    private static EventClusterDocument cluster(
            String id,
            String channelKey,
            String title,
            List<Double> vector,
            String safety,
            double heat
    ) {
        return new EventClusterDocument(
                null, id, channelKey, title, null, 1, 1, List.of("s1"), List.of("新华社"),
                List.of("a1"), vector, heat, safety, null, "ready", NOW, NOW, NOW, "1.0"
        );
    }

    private static SavedEventDocument saved(
            String savedId,
            String userId,
            String eventId,
            String folder,
            List<String> tags
    ) {
        return new SavedEventDocument(
                null, savedId, userId, eventId, eventId, folder, tags, "", false, NOW, NOW, "1.0"
        );
    }
}
