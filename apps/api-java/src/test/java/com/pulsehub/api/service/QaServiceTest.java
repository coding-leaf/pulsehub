package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.QaAskRequest;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.QaLogDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.SavedEventDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.QaLogRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.SavedEventRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;

class QaServiceTest {

    private final AuthenticatedUser user = new AuthenticatedUser("usr_1", "a@b.com", "user", "beta_free");

    @Test
    void rejectsInvalidInputAndUnpassedEventBeforeQuotaConsumption() {
        EventRepository eventRepo = mock(EventRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        RadarWorkspaceService workspaceService = mock(RadarWorkspaceService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        QuotaService quotaService = mock(QuotaService.class);
        AiRpcClient aiRpcClient = mock(AiRpcClient.class);

        QaService service = new QaService(
                eventRepo, radarRepo, mock(QaLogRepository.class),
                workspaceService, limiter, quotaService, aiRpcClient
        );

        // Short trimmed question
        assertThatThrownBy(() -> service.ask(user, new QaAskRequest(" a ", "global", null)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Invalid scope
        assertThatThrownBy(() -> service.ask(user, new QaAskRequest("有效问题", "invalid", null)))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Event not passed -> 404 without quota consumption
        when(eventRepo.findByEventIdAndSafetyStatus("evt_pending", SafetyStatus.PASSED.getValue()))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.ask(user, new QaAskRequest("该事件进展如何？", "event", "evt_pending")))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.EVENT_NOT_FOUND);

        // Unowned radar -> 404 without quota consumption
        when(radarRepo.findByRadarIdAndUserId("rad_other", "usr_1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.ask(user, new QaAskRequest("雷达里有什么进展？", "radar", "rad_other")))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);

        verify(limiter, never()).checkAllowed(any(), any());
        verify(quotaService, never()).consume(any(), any(), any());
        verify(aiRpcClient, never()).requestQaAsk(any());
    }

    @Test
    void asksInRadarAndEventScopeWithQuotaAndRpcForwarding() {
        EventRepository eventRepo = mock(EventRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        RadarWorkspaceService workspaceService = mock(RadarWorkspaceService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        QuotaService quotaService = mock(QuotaService.class);
        AiRpcClient aiRpcClient = mock(AiRpcClient.class);

        QaService service = new QaService(
                eventRepo, radarRepo, mock(QaLogRepository.class),
                workspaceService, limiter, quotaService, aiRpcClient
        );

        RadarRuleDocument owned = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "核电雷达", List.of("核电"), List.of(),
                "核电", List.of(), null, 0.62, true, null, Instant.now(), Instant.now(), "0.5"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(owned));
        when(workspaceService.resolvePassedRadarEventIds("usr_1", owned, 20))
                .thenReturn(List.of("evt_1", "evt_2"));

        QaAskResponse expected = new QaAskResponse(
                "qa_1", "radar", "rad_1", "近期有何关键进展？", "共有两项进展 [A1-S1]。",
                List.of(), List.of(), false, "passed", Instant.now()
        );
        when(aiRpcClient.requestQaAsk(any())).thenReturn(expected);

        QaAskResponse actual = service.ask(user, new QaAskRequest("  近期有何关键进展？  ", "radar", "rad_1"));
        assertThat(actual.qaId()).isEqualTo("qa_1");

        verify(limiter).checkAllowed(RateLimitPolicies.AI_QA, "usr_1");
        verify(quotaService).consume("usr_1", "beta_free", QuotaMetric.AI_QA);

        ArgumentCaptor<AiRpcClient.QaAskRpcRequest> reqCaptor = ArgumentCaptor.forClass(AiRpcClient.QaAskRpcRequest.class);
        verify(aiRpcClient).requestQaAsk(reqCaptor.capture());
        assertThat(reqCaptor.getValue().radarEventIds()).containsExactly("evt_1", "evt_2");
        assertThat(reqCaptor.getValue().question()).isEqualTo("近期有何关键进展？");

        // Passed event scope -> backfills event_id onto citations when missing
        EventDocument passedEvent = new EventDocument(
                null, "evt_ok", "evt_ok", "policy_macro", "政策发布", "导语", null,
                List.of(), List.of(), List.of(), List.of(), List.of(), 1, 1,
                "passed", true, 90.0, Instant.now(), Instant.now(), "0.5"
        );
        when(eventRepo.findByEventIdAndSafetyStatus("evt_ok", "passed")).thenReturn(Optional.of(passedEvent));
        when(aiRpcClient.requestQaAsk(any())).thenReturn(new QaAskResponse(
                "qa_2", "event", "evt_ok", "政策核心要点有哪些？", "共有两项要点 [A1-S1]。",
                List.of(),
                List.of(
                        new CitationDto("A1-S1", "art_1", "https://example.com/1", "求是网", "报道1", "摘录1"),
                        new CitationDto("A2-S1", "art_2", "https://example.com/2", "新华社", "报道2", "摘录2", "evt_explicit")
                ),
                false, "passed", Instant.now()
        ));
        QaAskResponse eventScoped = service.ask(user, new QaAskRequest("政策核心要点有哪些？", "event", "evt_ok"));
        assertThat(eventScoped.citations()).hasSize(2);
        assertThat(eventScoped.citations().get(0).eventId()).isEqualTo("evt_ok");
        assertThat(eventScoped.citations().get(1).eventId()).isEqualTo("evt_explicit");
    }

    @Test
    void listHistoryFiltersByScopeClampsLimitAndBackfillsEventId() {
        QaLogRepository qaLogRepo = mock(QaLogRepository.class);
        QaService service = new QaService(
                mock(EventRepository.class),
                mock(RadarRuleRepository.class),
                qaLogRepo,
                mock(RadarWorkspaceService.class),
                mock(SlidingWindowRateLimiter.class),
                mock(QuotaService.class),
                mock(AiRpcClient.class)
        );

        assertThatThrownBy(() -> service.listHistory(user, "bad_scope", null, 10))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        QaLogDocument eventLog = new QaLogDocument(
                "id_1", "qa_hist_1", "usr_1", "event", "evt_100",
                "事件影响如何？", "影响有限 [A1-S1]。",
                List.of(new QaLogDocument.QaKeyPoint("影响有限", "A1-S1")),
                List.of(new EventDocument.Citation("A1-S1", "art_1", "https://example.com/1", "新华社", "报道1", "摘录1", null)),
                false, "passed", "gpt-4o-mini", 120L, Instant.now(), "0.5"
        );
        when(qaLogRepo.findByUserIdAndScopeTypeAndScopeIdOrderByCreatedAtDesc(
                "usr_1", "event", "evt_100", PageRequest.of(0, 20)
        )).thenReturn(List.of(eventLog));

        List<QaAskResponse> eventHistory = service.listHistory(user, "event", "evt_100", 50);
        assertThat(eventHistory).hasSize(1);
        assertThat(eventHistory.get(0).qaId()).isEqualTo("qa_hist_1");
        assertThat(eventHistory.get(0).citations().get(0).eventId()).isEqualTo("evt_100");

        when(qaLogRepo.findByUserIdAndScopeTypeOrderByCreatedAtDesc(
                "usr_1", "global", PageRequest.of(0, 10)
        )).thenReturn(List.of());
        assertThat(service.listHistory(user, null, "ignored", 0)).isEmpty();
    }

    @Test
    void asksInLibraryScopeWithFolderFilteringFailClosedAndZeroQuotaShortCircuit() {
        EventRepository eventRepo = mock(EventRepository.class);
        SavedEventRepository savedRepo = mock(SavedEventRepository.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        QuotaService quotaService = mock(QuotaService.class);
        AiRpcClient aiRpcClient = mock(AiRpcClient.class);

        QaService service = new QaService(
                eventRepo,
                mock(RadarRuleRepository.class),
                mock(QaLogRepository.class),
                mock(RadarWorkspaceService.class),
                limiter,
                quotaService,
                aiRpcClient,
                null,
                null,
                savedRepo
        );

        // 1. Empty library -> short-circuit before rate limiter / quota / RPC
        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1")).thenReturn(List.of());
        QaAskResponse emptyAll = service.ask(user, new QaAskRequest("收藏里有哪些共性进展？", "library", null));
        assertThat(emptyAll.scopeType()).isEqualTo("library");
        assertThat(emptyAll.scopeId()).isEqualTo("all");
        assertThat(emptyAll.insufficientEvidence()).isTrue();
        assertThat(emptyAll.safetyStatus()).isEqualTo("passed");
        assertThat(emptyAll.answer()).contains("当前情报库暂无可供问答的已审校收藏事件");
        assertThat(emptyAll.citations()).isEmpty();
        assertThat(emptyAll.keyPoints()).isEmpty();
        verify(limiter, never()).checkAllowed(any(), any());
        verify(quotaService, never()).consume(any(), any(), any());
        verify(aiRpcClient, never()).requestQaAsk(any());

        // 2. Folder filtering + Fail-Closed exclusion + default folder ("默认收藏") + cap at 30
        Instant now = Instant.now();
        List<SavedEventDocument> savedDocs = new ArrayList<>();
        List<EventDocument> passedDocs = new ArrayList<>();
        // Default folder (blank folder) item
        savedDocs.add(new SavedEventDocument(
                "s_def", "sav_def", "usr_1", "evt_def", "evt_def", "  ", List.of(), "", true, now, now, "1.0"
        ));
        passedDocs.add(new EventDocument(
                null, "evt_def", "evt_def", "policy_macro", "默认文件夹政策", "导语", null,
                List.of(), List.of(), List.of(), List.of(), List.of(), 1, 1,
                "passed", true, 80.0, now, now, "1.0"
        ));
        // AI folder: blocked event (returned as non-passed or absent) + 1 valid duplicate + 31 passed events
        savedDocs.add(new SavedEventDocument(
                "s_blk", "sav_blk", "usr_1", "evt_blocked", "evt_blocked", "AI前沿", List.of(), "", true, now, now, "1.0"
        ));
        for (int i = 1; i <= 32; i++) {
            String eid = "evt_ai_" + i;
            savedDocs.add(new SavedEventDocument(
                    "s_" + i, "sav_" + i, "usr_1", eid, eid, "AI前沿", List.of(), "", false, now, now, "1.0"
            ));
            passedDocs.add(new EventDocument(
                    null, eid, eid, "tech_ai", "AI 进展 " + i, "客观摘要", null,
                    List.of(), List.of(), List.of(), List.of(), List.of(), 1, 1,
                    "passed", true, 70.0, now, now, "1.0"
            ));
        }
        // Duplicate of evt_ai_1 to verify distinct ordering
        savedDocs.add(new SavedEventDocument(
                "s_dup", "sav_dup", "usr_1", "evt_ai_1", "evt_ai_1", "AI前沿", List.of(), "", false, now, now, "1.0"
        ));
        // Add an event in DB with safety_status=blocked (defensive check)
        passedDocs.add(new EventDocument(
                null, "evt_blocked", "evt_blocked", "tech_ai", "违规内容", "摘要", null,
                List.of(), List.of(), List.of(), List.of(), List.of(), 1, 1,
                "blocked", true, 10.0, now, now, "1.0"
        ));
        when(savedRepo.findByUserIdOrderByPinnedDescUpdatedAtDesc("usr_1")).thenReturn(savedDocs);
        when(eventRepo.findByEventIdInAndSafetyStatus(any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            java.util.Collection<String> requested = inv.getArgument(0);
            String status = inv.getArgument(1);
            return passedDocs.stream()
                    .filter(e -> requested.contains(e.eventId()) && status.equals(e.safetyStatus()))
                    .toList();
        });

        // Empty non-existent folder -> short-circuit without consuming quota
        QaAskResponse emptyFolder = service.ask(user, new QaAskRequest("这个分组有啥进展？", "library", "不存在分组"));
        assertThat(emptyFolder.scopeId()).isEqualTo("不存在分组");
        assertThat(emptyFolder.insufficientEvidence()).isTrue();
        verify(quotaService, never()).consume(any(), any(), any());
        verify(aiRpcClient, never()).requestQaAsk(any());

        // Overlong folder scope_id -> 400 BAD_REQUEST
        assertThatThrownBy(() -> service.ask(user, new QaAskRequest("问题测试", "library", "超".repeat(41))))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Specific folder ("AI前沿") -> excludes evt_def & evt_blocked, deduplicates, caps at 30
        when(aiRpcClient.requestQaAsk(any())).thenReturn(new QaAskResponse(
                "qa_lib_1", "library", "AI前沿", "AI前沿有什么进展？", "汇总如下 [A1-S1]。",
                List.of(), List.of(), false, "passed", now
        ));
        QaAskResponse folderResp = service.ask(user, new QaAskRequest("AI前沿有什么进展？", "library", " AI前沿 "));
        assertThat(folderResp.qaId()).isEqualTo("qa_lib_1");
        verify(limiter).checkAllowed(RateLimitPolicies.AI_QA, "usr_1");
        verify(quotaService).consume("usr_1", "beta_free", QuotaMetric.AI_QA);

        ArgumentCaptor<AiRpcClient.QaAskRpcRequest> captor = ArgumentCaptor.forClass(AiRpcClient.QaAskRpcRequest.class);
        verify(aiRpcClient).requestQaAsk(captor.capture());
        assertThat(captor.getValue().scopeType()).isEqualTo("library");
        assertThat(captor.getValue().scopeId()).isEqualTo("AI前沿");
        assertThat(captor.getValue().radarEventIds())
                .hasSize(30)
                .doesNotContain("evt_def", "evt_blocked")
                .doesNotHaveDuplicates()
                .startsWith("evt_ai_1", "evt_ai_2");

        // All library ("ALL" case-insensitive -> normalized to "all") -> includes evt_def first (pinned) and caps at 30
        service.ask(user, new QaAskRequest("全部收藏有什么进展？", "library", "ALL"));
        verify(aiRpcClient, org.mockito.Mockito.times(2)).requestQaAsk(captor.capture());
        AiRpcClient.QaAskRpcRequest allReq = captor.getValue();
        assertThat(allReq.scopeType()).isEqualTo("library");
        assertThat(allReq.scopeId()).isEqualTo("all");
        assertThat(allReq.radarEventIds())
                .hasSize(30)
                .startsWith("evt_def", "evt_ai_1")
                .doesNotContain("evt_blocked");

        // Blank folder scope_id matches SavedEventDocument.DEFAULT_FOLDER ("默认收藏")
        service.ask(user, new QaAskRequest("默认收藏有什么内容？", "library", SavedEventDocument.DEFAULT_FOLDER));
        verify(aiRpcClient, org.mockito.Mockito.times(3)).requestQaAsk(captor.capture());
        assertThat(captor.getValue().scopeId()).isEqualTo(SavedEventDocument.DEFAULT_FOLDER);
        assertThat(captor.getValue().radarEventIds()).containsExactly("evt_def");
    }

    @Test
    void listHistorySupportsLibraryScopeDefaultAllAndFolder() {
        QaLogRepository qaLogRepo = mock(QaLogRepository.class);
        QaService service = new QaService(
                mock(EventRepository.class),
                mock(RadarRuleRepository.class),
                qaLogRepo,
                mock(RadarWorkspaceService.class),
                mock(SlidingWindowRateLimiter.class),
                mock(QuotaService.class),
                mock(AiRpcClient.class)
        );

        QaLogDocument allLog = new QaLogDocument(
                "id_lib_1", "qa_lib_all", "usr_1", "library", "all",
                "全部收藏有哪些趋势？", "汇总如下 [A1-S1]。",
                List.of(), List.of(), false, "passed", "gpt-4o-mini", 90L, Instant.now(), "1.0"
        );
        when(qaLogRepo.findByUserIdAndScopeTypeAndScopeIdOrderByCreatedAtDesc(
                "usr_1", "library", "all", PageRequest.of(0, 10)
        )).thenReturn(List.of(allLog));

        List<QaAskResponse> allHistory = service.listHistory(user, "library", null, 10);
        assertThat(allHistory).hasSize(1);
        assertThat(allHistory.get(0).scopeType()).isEqualTo("library");
        assertThat(allHistory.get(0).scopeId()).isEqualTo("all");

        assertThat(service.listHistory(user, "library", "  ", 10)).hasSize(1);
        assertThat(service.listHistory(user, "library", "ALL", 10)).hasSize(1);

        QaLogDocument folderLog = new QaLogDocument(
                "id_lib_2", "qa_lib_folder", "usr_1", "library", "AI前沿",
                "AI前沿有哪些进展？", "有两项进展 [A1-S1]。",
                List.of(), List.of(), false, "passed", "gpt-4o-mini", 85L, Instant.now(), "1.0"
        );
        when(qaLogRepo.findByUserIdAndScopeTypeAndScopeIdOrderByCreatedAtDesc(
                "usr_1", "library", "AI前沿", PageRequest.of(0, 10)
        )).thenReturn(List.of(folderLog));

        List<QaAskResponse> folderHistory = service.listHistory(user, "library", " AI前沿 ", 10);
        assertThat(folderHistory).hasSize(1);
        assertThat(folderHistory.get(0).qaId()).isEqualTo("qa_lib_folder");
        assertThat(folderHistory.get(0).scopeId()).isEqualTo("AI前沿");
    }
}
