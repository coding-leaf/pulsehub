package com.pulsehub.api.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.EventListItemResponse;
import com.pulsehub.api.api.dto.EventPageResponse;
import com.pulsehub.api.api.dto.EventQuery;
import com.pulsehub.api.api.dto.KeyMetricDto;
import com.pulsehub.api.api.dto.SourceMosaicDto;
import com.pulsehub.api.api.dto.SummaryRequestResponse;
import com.pulsehub.api.api.dto.TimelineNodeDto;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.EventSummaryCommandService;
import com.pulsehub.api.service.MarkdownBriefRenderer;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = EventController.class)
@Import({GlobalExceptionHandler.class, WebConfig.class, MarkdownBriefRenderer.class})
class EventControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EventQueryService eventQueryService;

    @MockitoBean
    private EventSummaryCommandService summaryCommandService;

    @Test
    void listEventsSupportsFiltersAndSnakeCasePagination() throws Exception {
        EventListItemResponse item = new EventListItemResponse(
                "evt_001",
                "evt_001",
                "ai_tech",
                "开源多语言嵌入模型发布",
                "重点聚焦 8K 上下文支持与检索效率。",
                "https://img.ithome.com/newsuploadfiles/2026/11/sample-cover.jpg",
                "ready",
                3,
                3,
                List.of("IT之家", "量子位", "Hacker News"),
                86.5,
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T10:30:00Z")
        );
        when(eventQueryService.listEvents(any(EventQuery.class)))
                .thenReturn(new EventPageResponse(2, 10, 12, List.of(item)));

        mockMvc.perform(get("/api/v1/events")
                        .param("channel_key", "ai_tech")
                        .param("q", "嵌入")
                        .param("sort", "latest")
                        .param("page", "2")
                        .param("page_size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.page_size").value(10))
                .andExpect(jsonPath("$.data.total").value(12))
                .andExpect(jsonPath("$.data.items[0].event_id").value("evt_001"))
                .andExpect(jsonPath("$.data.items[0].cover_image_url").value("https://img.ithome.com/newsuploadfiles/2026/11/sample-cover.jpg"))
                .andExpect(jsonPath("$.data.items[0].summary_status").value("ready"))
                .andExpect(jsonPath("$.data.items[0].distinct_sources").value(3));

        verify(eventQueryService).listEvents(new EventQuery("ai_tech", "嵌入", "latest", 2, 10));
    }

    @Test
    void listEventsRejectsInvalidSortWithBadRequest() throws Exception {
        mockMvc.perform(get("/api/v1/events").param("sort", "invalid_sort"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void getEventDetailReturnsFullStructure() throws Exception {
        EventDetailResponse detail = sampleDetail();
        when(eventQueryService.getEventDetail("evt_001")).thenReturn(detail);

        mockMvc.perform(get("/api/v1/events/evt_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.event_id").value("evt_001"))
                .andExpect(jsonPath("$.data.cover_image_url").value("https://img.ithome.com/newsuploadfiles/2026/11/sample-cover.jpg"))
                .andExpect(jsonPath("$.data.key_metrics[0].cite_id").value("A1-S1"))
                .andExpect(jsonPath("$.data.source_mosaic[0].source_id").value("ithome"))
                .andExpect(jsonPath("$.data.timeline[0].node_type").value("首发"))
                .andExpect(jsonPath("$.data.citations[0].verbatim_quote").value("原句摘录内容。"));
    }

    @Test
    void blockedOrPendingEventReturns404WithZeroTitleLeakage() throws Exception {
        when(eventQueryService.getEventDetail("evt_blocked"))
                .thenThrow(new PulseHubException(ErrorCode.EVENT_NOT_FOUND));

        mockMvc.perform(get("/api/v1/events/evt_blocked"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(content().string(not(containsString("blocked_secret_title"))));
    }

    @Test
    void requestSummaryReturns202Accepted() throws Exception {
        when(summaryCommandService.requestSummary(eq("evt_pending"), any()))
                .thenReturn(new SummaryRequestResponse("evt_pending", "generating", true));

        mockMvc.perform(post("/api/v1/events/evt_pending/summarize")
                        .header("X-Trace-Id", "tr_test_123"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.cluster_id").value("evt_pending"))
                .andExpect(jsonPath("$.data.summary_status").value("generating"))
                .andExpect(jsonPath("$.data.accepted").value(true));
    }

    @Test
    void exportMarkdownReturnsTextMarkdownWithCitations() throws Exception {
        when(eventQueryService.getEventDetail("evt_001")).thenReturn(sampleDetail());

        mockMvc.perform(get("/api/v1/events/evt_001/export.md"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("text/markdown")))
                .andExpect(content().string(containsString("# 开源多语言嵌入模型发布")))
                .andExpect(content().string(containsString("AI 与科技")))
                .andExpect(content().string(containsString("[1](https://www.ithome.com/0/800/001.htm)")))
                .andExpect(content().string(containsString("## 参考来源")))
                .andExpect(content().string(not(containsString("[A1-S1]"))))
                .andExpect(content().string(containsString("> 原句摘录内容。")));
    }

    @Test
    void exportMarkdownReturns404ForBlockedEvent() throws Exception {
        when(eventQueryService.getEventDetail("evt_blocked"))
                .thenThrow(new PulseHubException(ErrorCode.EVENT_NOT_FOUND));

        mockMvc.perform(get("/api/v1/events/evt_blocked/export.md"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));
    }

    private static EventDetailResponse sampleDetail() {
        return new EventDetailResponse(
                "evt_001",
                "evt_001",
                "ai_tech",
                "开源多语言嵌入模型发布",
                "客观导语文本。",
                "https://img.ithome.com/newsuploadfiles/2026/11/sample-cover.jpg",
                "ready",
                2,
                2,
                List.of("IT之家", "量子位"),
                86.5,
                List.of(new KeyMetricDto("向量维度", "1024 维", "默认输出", "A1-S1")),
                List.of(new SourceMosaicDto("ithome", "IT之家", "披露硬件门槛", "A1-S1")),
                List.of(new TimelineNodeDto(Instant.parse("2026-11-25T08:00:00Z"), "首发", "公布模型权重。", "A1-S1")),
                List.of(new CitationDto(
                        "A1-S1",
                        "art_1",
                        "https://www.ithome.com/0/800/001.htm",
                        "IT之家",
                        "原文标题",
                        "原句摘录内容。"
                )),
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T10:30:00Z")
        );
    }
}
