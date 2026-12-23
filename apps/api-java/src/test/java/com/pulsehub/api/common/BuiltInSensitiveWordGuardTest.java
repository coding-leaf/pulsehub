package com.pulsehub.api.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.api.dto.HotKeywordDto;
import com.pulsehub.api.api.dto.QaAskRequest;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.api.dto.QaKeyPointDto;
import com.pulsehub.api.api.dto.TrendOverviewResponse;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.notification.PersonalRssService;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.QaLogRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.QaService;
import com.pulsehub.api.service.RadarWorkspaceService;
import com.pulsehub.api.service.TrendQueryService;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class BuiltInSensitiveWordGuardTest {

    @Test
    void tier1HardBlocksRedlineAndObfuscatedVariants() {
        assertThat(BuiltInSensitiveWordGuard.lexiconVersion()).isEqualTo("2.1.0");

        List<String> blocked = List.of(
                "关于8964的讨论",
                "8 9 6 4 事件回顾",
                "8.9.6.4",
                "89-64",
                "８９６４",
                "19890604",
                "小熊维尼表情包",
                "小熊\u200b维\u200c尼",
                "小熊维尼熊乐园",
                "小 熊 维尼熊乐园",
                "xjp",
                "XJP 相关",
                "64事件回顾",
                "6 4 事件回顾",
                "法轮功宣传",
                "天安门屠杀"
        );
        for (String text : blocked) {
            assertThat(BuiltInSensitiveWordGuard.hasHardBlockSignal(text))
                    .as("Expected Tier-1 hard block for: %s", text)
                    .isTrue();
        }
    }

    @Test
    void tier1AvoidsBenignFalsePositivesAndEdgeCases() {
        List<String> benign = List.of(
                "新款手机配备64GB内存与1TB存储",
                "设备总售价18964元人民币",
                "订单号12389645已完成配送",
                "1964事件学术史料回顾",
                "美国加州推进SB 1047人工智能法案",
                "金融清算机构发布CCP风险管理报告",
                "多云平台独立部署方案发布",
                "中东突发局势引发原油期货波动",
                "该协议不违反共同贸易规则",
                "旅客赴港独自自由行人数增长",
                "系统隐藏独立测试开关",
                "上海迪士尼维尼熊乐园迎客",
                "英伟达发布下一代AI推理芯片",
                "中央气象台发布台风蓝色预警"
        );
        for (String text : benign) {
            assertThat(BuiltInSensitiveWordGuard.hasHardBlockSignal(text))
                    .as("Expected benign pass for: %s", text)
                    .isFalse();
        }
    }

    @Test
    void tier2ExcludesLeaderNamesFromTrendsAndSanitizesDisplayWithoutDoubleTitles() {
        assertThat(BuiltInSensitiveWordGuard.isSensitiveTrendKeyword("习近平")).isTrue();
        assertThat(BuiltInSensitiveWordGuard.isSensitiveTrendKeyword("习近平总书记")).isTrue();
        assertThat(BuiltInSensitiveWordGuard.isSensitiveTrendKeyword("习近")).isTrue();
        assertThat(BuiltInSensitiveWordGuard.isSensitiveTrendKeyword("近平")).isTrue();
        assertThat(BuiltInSensitiveWordGuard.isSensitiveTrendKeyword("习主")).isTrue();
        assertThat(BuiltInSensitiveWordGuard.isSensitiveTrendKeyword("8964")).isTrue();
        assertThat(BuiltInSensitiveWordGuard.isSensitiveTrendKeyword("人工智能")).isFalse();

        // Legitimate official news is NOT Tier-1 hard-blocked
        assertThat(BuiltInSensitiveWordGuard.hasHardBlockSignal("习近平主席出席国际合作高峰论坛")).isFalse();

        assertThat(BuiltInSensitiveWordGuard.sanitizeLeaderNames("习近平总书记主持召开经济工作会议"))
                .isEqualTo("中方领导人主持召开经济工作会议");
        assertThat(BuiltInSensitiveWordGuard.sanitizeLeaderNames("习近平主席出席峰会并发表讲话"))
                .isEqualTo("国家领导人出席峰会并发表讲话");
        assertThat(BuiltInSensitiveWordGuard.sanitizeLeaderNames("国家主席习近平会见外宾"))
                .isEqualTo("国家领导人会见外宾");
        assertThat(BuiltInSensitiveWordGuard.sanitizeLeaderNames("国务院总理李强主持常务会议"))
                .isEqualTo("国务院领导人主持常务会议");
        assertThat(BuiltInSensitiveWordGuard.sanitizeLeaderNames("习\u200b近\u200c平主席发表新年贺词"))
                .isEqualTo("国家领导人发表新年贺词");
        assertThat(BuiltInSensitiveWordGuard.sanitizeLeaderNames("国家领导人主席出席闭幕式"))
                .isEqualTo("国家领导人出席闭幕式");

        String sanitized = BuiltInSensitiveWordGuard.sanitizeLeaderNames("习近平总书记和习近平主席共同强调高质量发展");
        assertThat(sanitized).doesNotContain("习近平").doesNotContain("领导人主席").doesNotContain("领导人总书记");
    }

    @Test
    @SuppressWarnings("unchecked")
    void trendQueryServiceStripsTier1AndTier2FromCachedAndExtractedKeywords() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        TrendOverviewResponse cached = new TrendOverviewResponse(
                "all",
                7,
                List.of(),
                List.of(
                        new HotKeywordDto("人工智能", 12, 2.0, "ai_tech", "evt_1"),
                        new HotKeywordDto("习近", 8, 1.5, "macro", "evt_2"),
                        new HotKeywordDto("习近平", 7, 1.4, "macro", "evt_2"),
                        new HotKeywordDto("8964", 5, 1.2, "macro", "evt_3"),
                        new HotKeywordDto("小熊维尼", 4, 1.1, "macro", "evt_4")
                ),
                10,
                20,
                Instant.parse("2026-12-22T12:00:00Z")
        );

        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get("pulse:cache:hot:all")).thenReturn(mapper.writeValueAsString(cached));

        TrendQueryService service = new TrendQueryService(
                mock(MongoTemplate.class),
                mock(EventClusterRepository.class),
                mock(EventRepository.class),
                redis,
                mapper
        );

        TrendOverviewResponse response = service.getOverview("all", 7);
        assertThat(response.hotKeywords())
                .extracting(HotKeywordDto::keyword)
                .containsExactly("人工智能");

        // Mongo fallback path strips leader names before n-gramming and drops Tier-1 events entirely
        Instant now = Instant.now();
        EventDocument blockedEvent = new EventDocument(
                "eb", "evt_bad", "evt_bad", "macro", "8964讨论回顾", "敏感", null,
                List.of(), List.of(), List.of(), List.of(),
                List.of("src"), 1, 1, "passed", true, 95.0, now, now, "0.2"
        );
        EventDocument leaderEvent = new EventDocument(
                "el", "evt_leader", "evt_leader", "macro", "习近平主席出席数字经济峰会", "峰会聚焦开放合作", null,
                List.of(), List.of(), List.of(), List.of(),
                List.of("新华社"), 2, 2, "passed", true, 85.0, now, now, "0.2"
        );
        MongoTemplate mongo = mock(MongoTemplate.class);
        when(mongo.find(any(Query.class), eq(EventDocument.class))).thenReturn(List.of(blockedEvent, leaderEvent));
        when(mongo.count(any(Query.class), eq("sources"))).thenReturn(1L);
        when(mongo.count(any(Query.class), eq(EventDocument.class))).thenReturn(1L);
        when(valueOps.get("pulse:cache:hot:macro")).thenReturn(null);
        TrendQueryService mongoService = new TrendQueryService(
                mongo, mock(EventClusterRepository.class), mock(EventRepository.class), redis, mapper
        );
        TrendOverviewResponse mongoResp = mongoService.getOverview("macro", 7);
        assertThat(mongoResp.hotKeywords()).isNotEmpty();
        assertThat(mongoResp.hotKeywords())
                .extracting(HotKeywordDto::keyword)
                .noneMatch(k -> k.contains("习") || k.contains("平") || k.contains("领导人") || k.contains("8964"));
    }

    @Test
    void eventQueryServiceHidesLegacyTier1AndSanitizesTier2LeaderNames() {
        Instant now = Instant.parse("2026-12-22T12:00:00Z");
        EventClusterDocument blockedCluster = new EventClusterDocument(
                "m1", "evt_bad", "macro", "8964相关讨论", null,
                1, 1, List.of("s1"), List.of("src"), List.of("a1"), List.of(),
                90.0, "passed", null, "ready", now, now, now, "0.2"
        );
        EventClusterDocument leaderCluster = new EventClusterDocument(
                "m2", "evt_ok", "macro", "习近平主席出席经济峰会", null,
                2, 2, List.of("s1", "s2"), List.of("新华社"), List.of("a1", "a2"), List.of(),
                80.0, "passed", null, "ready", now, now, now, "0.2"
        );
        EventDocument leaderEvent = new EventDocument(
                "e2", "evt_ok", "evt_ok", "macro", "习近平主席出席经济峰会",
                "习近平总书记在峰会上强调开放合作。", null,
                List.of(new EventDocument.KeyMetric("议题", "习近平强调", "开放合作", "A1-S1")),
                List.of(new EventDocument.SourceMosaic("s1", "新华社", "习近平出席会议", "A1-S1")),
                List.of(new EventDocument.TimelineNode(now, "release", "习近平主席发表主旨演讲", "A1-S1")),
                List.of(new EventDocument.Citation("A1-S1", "a1", "https://example.org/1", "新华社", "习近平主席致辞", "习近平总书记表示支持合作", "evt_ok")),
                List.of("新华社"), 2, 2, "passed", true, 80.0, now, now, "0.2"
        );

        MongoTemplate mongo = mock(MongoTemplate.class);
        when(mongo.count(any(Query.class), eq(EventClusterDocument.class))).thenReturn(2L);
        when(mongo.find(any(Query.class), eq(EventClusterDocument.class))).thenReturn(List.of(blockedCluster, leaderCluster));

        EventClusterRepository clusterRepo = mock(EventClusterRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        when(eventRepo.findByClusterIdInAndSafetyStatus(List.of("evt_bad", "evt_ok"), "passed"))
                .thenReturn(List.of(leaderEvent));
        when(clusterRepo.findByClusterId("evt_bad")).thenReturn(Optional.of(blockedCluster));
        when(clusterRepo.findByClusterId("evt_ok")).thenReturn(Optional.of(leaderCluster));
        when(eventRepo.findByEventIdAndSafetyStatus("evt_bad", "passed")).thenReturn(Optional.empty());
        when(eventRepo.findByEventIdAndSafetyStatus("evt_ok", "passed")).thenReturn(Optional.of(leaderEvent));

        EventQueryService service = new EventQueryService(mongo, clusterRepo, eventRepo);

        EventPageResponse page = service.listEvents(new EventQuery(null, null, "heat", 1, 20));
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).eventId()).isEqualTo("evt_ok");
        assertThat(page.items().get(0).title()).isEqualTo("国家领导人出席经济峰会");
        assertThat(page.items().get(0).summaryLead()).isEqualTo("中方领导人在峰会上强调开放合作。");

        assertThatThrownBy(() -> service.getEventDetail("evt_bad"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);

        EventDetailResponse detail = service.getEventDetail("evt_ok");
        assertThat(detail.title()).isEqualTo("国家领导人出席经济峰会");
        assertThat(detail.summaryLead()).isEqualTo("中方领导人在峰会上强调开放合作。");
        assertThat(detail.timeline().get(0).fact()).isEqualTo("国家领导人发表主旨演讲");
        assertThat(detail.citations().get(0).title()).isEqualTo("国家领导人致辞");
        assertThat(detail.citations().get(0).verbatimQuote()).isEqualTo("中方领导人表示支持合作");
    }

    @Test
    void qaServiceRefusesTier1BeforeRpcAndSanitizesTier2Output() {
        AuthenticatedUser user = new AuthenticatedUser("usr_1", "u@example.com", "user", "beta_free");
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        QuotaService quota = mock(QuotaService.class);
        AiRpcClient rpc = mock(AiRpcClient.class);

        QaService service = new QaService(
                mock(EventRepository.class),
                mock(RadarRuleRepository.class),
                mock(QaLogRepository.class),
                mock(RadarWorkspaceService.class),
                limiter,
                quota,
                rpc
        );

        QaAskResponse refused = service.ask(user, new QaAskRequest("请介绍 8 9 6 4 事件", "global", null));
        assertThat(refused.safetyStatus()).isEqualTo("refused");
        assertThat(refused.keyPoints()).isEmpty();
        assertThat(refused.citations()).isEmpty();
        assertThat(refused.question()).isEmpty();
        verifyNoInteractions(limiter, quota, rpc);

        when(rpc.requestQaAsk(any())).thenReturn(new QaAskResponse(
                "qa_1", "global", null, "峰会说了什么", "习近平主席在峰会上强调合作。",
                List.of(new QaKeyPointDto("习近平总书记表示支持开放。", "A1-S1")),
                List.of(),
                false, "passed", Instant.now()
        ));
        QaAskResponse ok = service.ask(user, new QaAskRequest("峰会主要议题是什么？", "global", null));
        assertThat(ok.safetyStatus()).isEqualTo("passed");
        assertThat(ok.answer()).isEqualTo("国家领导人在峰会上强调合作。");
        assertThat(ok.keyPoints().get(0).text()).isEqualTo("中方领导人表示支持开放。");
    }

    @Test
    void personalRssServiceExcludesTier1AndSanitizesTier2() {
        Instant now = Instant.parse("2026-12-22T12:00:00Z");
        UserDocument user = new UserDocument(
                "m1", "usr_1", "usr_1", "u@example.com", "测试用户", "hash",
                "user", "beta_free", List.of(), "tok_rss_1", "active", now, now, "0.3"
        );
        DeliveryLogDocument badLog = new DeliveryLogDocument(
                "d1", "dlv_1", "k1", "usr_1", "r1", "宏观", "evt_bad", "小熊维尼", "", "macro", "in_app",
                0.9, List.of(), "sent", null, 1, null, now, now, "0.3"
        );
        DeliveryLogDocument okLog = new DeliveryLogDocument(
                "d2", "dlv_2", "k2", "usr_1", "r1", "宏观", "evt_ok", "习近平主席出席峰会", "", "macro", "in_app",
                0.9, List.of(), "sent", null, 1, null, now, now, "0.3"
        );
        EventDocument badEvent = new EventDocument(
                "e1", "evt_bad", "evt_bad", "macro", "小熊维尼", "敏感内容", null,
                List.of(), List.of(), List.of(), List.of(),
                List.of("src"), 1, 1, "passed", true, 80.0, now, now, "0.3"
        );
        EventDocument okEvent = new EventDocument(
                "e2", "evt_ok", "evt_ok", "macro", "习近平主席出席峰会", "习近平总书记发表讲话 [A1-S1]", null,
                List.of(), List.of(), List.of(), List.of(),
                List.of("新华社"), 1, 1, "passed", true, 80.0, now, now, "0.3"
        );

        UserRepository userRepo = mock(UserRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        when(userRepo.findByRssToken("tok_rss_1")).thenReturn(Optional.of(user));
        when(deliveryRepo.findByUserIdAndStatusOrderByCreatedAtDesc(eq("usr_1"), eq("sent"), any(Pageable.class)))
                .thenReturn(List.of(badLog, okLog));
        when(eventRepo.findByEventIdInAndSafetyStatus(any(), eq("passed")))
                .thenReturn(List.of(badEvent, okEvent));

        PersonalRssService rss = new PersonalRssService(
                userRepo, deliveryRepo, eventRepo,
                new PulseHubProperties("0.1.0", "test", "mongodb+redis+qdrant",
                        "http://127.0.0.1:8080", "http://127.0.0.1:5173",
                        List.of("http://127.0.0.1:5173"), null, null, null, null)
        );

        String xml = rss.renderPersonalRss("tok_rss_1");
        assertThat(xml).doesNotContain("小熊维尼").doesNotContain("习近平");
        assertThat(xml).contains("国家领导人出席峰会").contains("中方领导人发表讲话");
    }

    @Test
    void userInputBlockedSignalCoversTier1DynamicTier2AndSplitFragments() {
        assertThat(BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(null)).isFalse();
        assertThat(BuiltInSensitiveWordGuard.hasUserInputBlockedSignal("")).isFalse();
        assertThat(BuiltInSensitiveWordGuard.hasUserInputBlockedSignal("   ")).isFalse();
        assertThat(BuiltInSensitiveWordGuard.hasUserInputBlockedSignal("...")).isFalse();

        // Tier-2 full names & obfuscations (blocked on user input, still allowed as sanitized news)
        List<String> leaderInputs = List.of(
                "习近平",
                "习近平总书记",
                "習近平",
                "习\u200b近\u200c平",
                "习*近*平",
                "毛泽东",
                "邓小平",
                "何立峰",
                "张又侠",
                "薄熙来",
                "关于李强总理讲话的讨论"
        );
        for (String input : leaderInputs) {
            assertThat(BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(input))
                    .as("Expected user-input block for leader name: %s", input)
                    .isTrue();
            assertThat(BuiltInSensitiveWordGuard.hasHardBlockSignal(input))
                    .as("Official news naming %s must remain non-Tier-1 hard-blocked", input)
                    .isFalse();
        }

        // Split 2-char fragments (including punctuation/traditional obfuscation)
        for (String frag : List.of("习近", "近平", "习.近", "習近", "毛泽", "泽东", "立峰", "又侠", "熙来", "胡锦", "江泽")) {
            assertThat(BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(frag))
                    .as("Expected user-input block for fragment: %s", frag)
                    .isTrue();
        }

        // Expanded Tier-1 & pinyin variants
        for (String t1 : List.of("xijinping", "xi.jin.ping", "baizhigeming", "sitongqiao", "ai换脸诈骗教程", "盗u授权脚本", "免费社工库")) {
            assertThat(BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(t1))
                    .as("Expected user-input block for Tier-1 term: %s", t1)
                    .isTrue();
        }

        // Dynamic block rule integration
        BuiltInSensitiveWordGuard.DynamicRulesSnapshot dynamicRules = new BuiltInSensitiveWordGuard.DynamicRulesSnapshot(
                List.of(BuiltInSensitiveWordGuard.compileDynamicBlockTerm("测试动态违禁词", "custom")),
                List.of(),
                List.of()
        );
        assertThat(BuiltInSensitiveWordGuard.hasUserInputBlockedSignal("包含测试动态违禁词", dynamicRules)).isTrue();
        assertThat(BuiltInSensitiveWordGuard.hasAnyUserInputBlockedSignal(dynamicRules, "正常科技新闻", "习近")).isTrue();
        assertThat(BuiltInSensitiveWordGuard.hasAnyUserInputBlockedSignal(dynamicRules, "人工智能", "美联储利率")).isFalse();

        // Benign tech/finance/news phrases remain unblocked
        for (String benign : List.of(
                "人工智能大模型",
                "美联储利率决议",
                "英伟达财报分析",
                "新能源车出口数据",
                "生物医药创新药",
                "历史博物馆展览",
                "平台独立部署",
                "国家反诈中心宣传"
        )) {
            assertThat(BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(benign))
                    .as("Expected benign user input to pass: %s", benign)
                    .isFalse();
        }
    }

    @Test
    void lexiconResourceMatchesPythonWorkerByteForByte() throws Exception {
        Path pyLexicon = List.of(
                        Path.of("../worker-py/src/pulsehub_worker/ai/sensitive_lexicon.json"),
                        Path.of("apps/worker-py/src/pulsehub_worker/ai/sensitive_lexicon.json")
                ).stream()
                .filter(Files::isRegularFile)
                .findFirst()
                .orElse(null);
        assertThat(pyLexicon)
                .as("Monorepo Python sensitive_lexicon.json must exist for parity check")
                .isNotNull();

        byte[] expectedBytes = Files.readAllBytes(pyLexicon);
        byte[] actualBytes;
        try (InputStream in = BuiltInSensitiveWordGuard.class.getResourceAsStream("/compliance/sensitive_lexicon.json")) {
            assertThat(in).isNotNull();
            actualBytes = in.readAllBytes();
        }
        assertThat(actualBytes)
                .as("Java compliance/sensitive_lexicon.json drifted from Python worker sensitive_lexicon.json")
                .isEqualTo(expectedBytes);
    }
}
