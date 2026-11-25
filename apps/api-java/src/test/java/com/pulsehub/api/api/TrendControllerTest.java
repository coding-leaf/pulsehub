package com.pulsehub.api.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.EventTrendPointDto;
import com.pulsehub.api.api.dto.EventTrendResponse;
import com.pulsehub.api.api.dto.HotKeywordDto;
import com.pulsehub.api.api.dto.TrendOverviewResponse;
import com.pulsehub.api.api.dto.TrendSeriesPointDto;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.service.TrendQueryService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = TrendController.class)
@Import({GlobalExceptionHandler.class, WebConfig.class})
class TrendControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TrendQueryService trendQueryService;

    @Test
    void getTrendsOverviewReturnsSnakeCasePayload() throws Exception {
        TrendOverviewResponse response = new TrendOverviewResponse(
                "ai_tech",
                7,
                List.of(new TrendSeriesPointDto("2026-11-25", 18, 64, 62.4, 94.2)),
                List.of(new HotKeywordDto("鸿蒙", 6, 2.4, "ai_tech", "evt_001")),
                26L,
                42L,
                Instant.parse("2026-11-25T15:00:00Z")
        );
        when(trendQueryService.getOverview("ai_tech", 7)).thenReturn(response);

        mockMvc.perform(get("/api/v1/trends/overview")
                        .param("channel_key", "ai_tech")
                        .param("days", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.channel_key").value("ai_tech"))
                .andExpect(jsonPath("$.data.days").value(7))
                .andExpect(jsonPath("$.data.series[0].bucket").value("2026-11-25"))
                .andExpect(jsonPath("$.data.series[0].event_count").value(18))
                .andExpect(jsonPath("$.data.series[0].article_count").value(64))
                .andExpect(jsonPath("$.data.series[0].avg_heat").value(62.4))
                .andExpect(jsonPath("$.data.series[0].max_heat").value(94.2))
                .andExpect(jsonPath("$.data.hot_keywords[0].keyword").value("鸿蒙"))
                .andExpect(jsonPath("$.data.hot_keywords[0].burst_ratio").value(2.4))
                .andExpect(jsonPath("$.data.hot_keywords[0].sample_event_id").value("evt_001"))
                .andExpect(jsonPath("$.data.active_sources_count").value(26))
                .andExpect(jsonPath("$.data.total_passed_events").value(42))
                .andExpect(jsonPath("$.data.updated_at").value("2026-11-25T15:00:00Z"));

        verify(trendQueryService).getOverview("ai_tech", 7);
    }

    @Test
    void getTrendsOverviewRejectsInvalidDaysWith400() throws Exception {
        when(trendQueryService.getOverview(null, 31))
                .thenThrow(new PulseHubException(ErrorCode.BAD_REQUEST, "days must be between 1 and 30"));

        mockMvc.perform(get("/api/v1/trends/overview").param("days", "31"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void getEventTrendReturnsTimeSeriesForPassedEvent() throws Exception {
        EventTrendResponse response = new EventTrendResponse(
                "evt_001",
                "ai_tech",
                List.of(
                        new EventTrendPointDto(Instant.parse("2026-11-25T10:00:00Z"), 71.0, 2, 2),
                        new EventTrendPointDto(Instant.parse("2026-11-25T12:00:00Z"), 86.5, 4, 3)
                )
        );
        when(trendQueryService.getEventTrend("evt_001", 7)).thenReturn(response);

        mockMvc.perform(get("/api/v1/events/evt_001/trend"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.event_id").value("evt_001"))
                .andExpect(jsonPath("$.data.channel_key").value("ai_tech"))
                .andExpect(jsonPath("$.data.points[0].heat_score").value(71.0))
                .andExpect(jsonPath("$.data.points[1].article_velocity").value(4))
                .andExpect(jsonPath("$.data.points[1].source_diversity").value(3));
    }

    @Test
    void getEventTrendReturns404FailClosedWithoutLeakingData() throws Exception {
        when(trendQueryService.getEventTrend("evt_blocked", 7))
                .thenThrow(new PulseHubException(ErrorCode.EVENT_NOT_FOUND));

        mockMvc.perform(get("/api/v1/events/evt_blocked/trend"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(content().string(not(containsString("blocked_secret"))));
    }
}
