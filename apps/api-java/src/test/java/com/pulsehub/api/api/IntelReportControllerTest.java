package com.pulsehub.api.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.IntelReportDtos.CreateReportShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.DeleteReportResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.PublicShareResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.PublicSharedReportDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportListResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportShareItem;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportShareListResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportSummaryItem;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.service.IntelReportService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {
        IntelReportController.class,
        PublicShareController.class
})
@Import({
        GlobalExceptionHandler.class,
        WebConfig.class,
        AuthInterceptor.class,
        JwtTokenProvider.class
})
class IntelReportControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private IntelReportService reportService;

    @Test
    void reportEndpointsRequireAuthAndReturnSnakeCaseContract() throws Exception {
        mockMvc.perform(get("/api/v1/reports"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        String token = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_1", "alice@example.com", "user", "pro"));
        Instant now = Instant.parse("2026-12-23T08:00:00Z");

        when(reportService.listReports(any(), eq(1), eq(20))).thenReturn(new ReportListResponse(
                List.of(new ReportSummaryItem(
                        "rpt_1", "周报标题", "weekly_brief", "events", null, 2,
                        "摘要", "deepseek-chat", 1500, 0.001, 0.0072, 1L, "completed", null, null, now, now
                )),
                1, 20, 1L
        ));

        mockMvc.perform(get("/api/v1/reports")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].report_id").value("rpt_1"))
                .andExpect(jsonPath("$.data.items[0].cost_cny").value(0.0072))
                .andExpect(jsonPath("$.data.items[0].active_share_count").value(1))
                .andExpect(jsonPath("$.data.items[0].status").value("completed"))
                .andExpect(jsonPath("$.data.items[0].trigger_type").value("manual"));

        ReportDetailResponse detail = new ReportDetailResponse(
                "rpt_1", "周报标题", "weekly_brief", "events", null, List.of("evt_1"),
                null, "摘要", List.of(), List.of(), List.of(), "我的批注",
                "deepseek-chat", 1000, 500, 1500, 0.001, 0.0072, 0, null, "completed", null, null, now, now
        );
        ReportDetailResponse queuedDetail = new ReportDetailResponse(
                "rpt_1", "行业周报（生成中…）", "weekly_brief", "events", null, List.of("evt_1"),
                null, "", List.of(), List.of(), List.of(), null,
                "", 0, 0, 0, 0.0, 0.0, 0, null, "queued", null, null, now, now
        );
        when(reportService.generateReport(any(), any())).thenReturn(queuedDetail);
        when(reportService.retryReport(any(), eq("rpt_1"))).thenReturn(queuedDetail);
        when(reportService.getReportDetail(any(), eq("rpt_1"))).thenReturn(detail);
        when(reportService.updateReport(any(), eq("rpt_1"), any())).thenReturn(detail);
        when(reportService.deleteReport(any(), eq("rpt_1"))).thenReturn(new DeleteReportResponse(true, "rpt_1"));
        when(reportService.exportReportMarkdown(any(), eq("rpt_1"), eq("markdown")))
                .thenReturn("# 周报标题\n\n摘要内容\n");

        mockMvc.perform(post("/api/v1/reports/generate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"template_type\":\"weekly_brief\",\"source_mode\":\"events\",\"event_ids\":[\"evt_1\"]}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("queued"))
                .andExpect(jsonPath("$.data.error_code").value(nullValue()))
                .andExpect(jsonPath("$.data.error_message").value(nullValue()))
                .andExpect(jsonPath("$.data.redacted_event_count").value(0));

        mockMvc.perform(post("/api/v1/reports/rpt_1/retry")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.report_id").value("rpt_1"))
                .andExpect(jsonPath("$.data.status").value("queued"));

        mockMvc.perform(patch("/api/v1/reports/rpt_1")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"周报标题\",\"user_notes\":\"我的批注\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user_notes").value("我的批注"));

        mockMvc.perform(get("/api/v1/reports/rpt_1/export?format=markdown")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("text/markdown")))
                .andExpect(content().string(containsString("# 周报标题")));

        ReportShareItem shareItem = new ReportShareItem(
                "shr_1", "rpt_1", "abcdef12", true, "active", now, 0L, null, null, now);
        when(reportService.listShares(any(), eq("rpt_1")))
                .thenReturn(new ReportShareListResponse(List.of(shareItem)));
        when(reportService.createShare(any(), eq("rpt_1"), any()))
                .thenReturn(new CreateReportShareResponse("abcdef123456", "/share/abcdef123456", shareItem));
        when(reportService.revokeShare(any(), eq("rpt_1"), eq("shr_1"))).thenReturn(shareItem);

        mockMvc.perform(post("/api/v1/reports/rpt_1/shares")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expires_in_days\":7,\"passcode\":\"1234\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.share_path").value("/share/abcdef123456"));

        mockMvc.perform(delete("/api/v1/reports/rpt_1/shares/shr_1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.share_id").value("shr_1"));

        mockMvc.perform(delete("/api/v1/reports/rpt_1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true));
    }

    @Test
    void publicShareEndpointsWorkWithoutLoginAndHideLockedPayload() throws Exception {
        Instant now = Instant.parse("2026-12-23T08:00:00Z");
        when(reportService.getPublicShare(eq("tok_locked"), any()))
                .thenReturn(new PublicShareResponse(true, true, null, now, null, null, null));

        mockMvc.perform(get("/api/v1/public/shares/tok_locked"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.locked").value(true))
                .andExpect(jsonPath("$.data.title").value(nullValue()))
                .andExpect(jsonPath("$.data.report").value(nullValue()));

        PublicSharedReportDto sharedReport = new PublicSharedReportDto(
                "公开周报", "weekly_brief", "摘要", List.of(), List.of(), List.of(), 1, 0, null, now, now);
        when(reportService.unlockPublicShare(eq("tok_locked"), eq("9999"), any()))
                .thenReturn(new PublicShareResponse(false, true, null, now, now, 3L, sharedReport));
        when(reportService.unlockPublicShare(eq("tok_locked"), eq("wrong"), any()))
                .thenThrow(new PulseHubException(ErrorCode.BAD_REQUEST, "访问口令不正确"));

        mockMvc.perform(post("/api/v1/public/shares/tok_locked/unlock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"passcode\":\"wrong\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(post("/api/v1/public/shares/tok_locked/unlock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"passcode\":\"9999\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.locked").value(false))
                .andExpect(jsonPath("$.data.view_count").value(3))
                .andExpect(jsonPath("$.data.report.title").value("公开周报"));
    }
}
