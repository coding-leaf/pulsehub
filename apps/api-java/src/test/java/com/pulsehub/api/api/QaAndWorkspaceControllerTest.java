package com.pulsehub.api.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.QaAskResponse;
import com.pulsehub.api.api.dto.QaKeyPointDto;
import com.pulsehub.api.api.dto.RadarActivityPointDto;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.api.dto.RadarTrackFromEventResponse;
import com.pulsehub.api.api.dto.RadarWorkspaceResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.service.QaService;
import com.pulsehub.api.service.RadarService;
import com.pulsehub.api.service.RadarWorkspaceService;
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
        RadarController.class,
        QaController.class
})
@Import({
        GlobalExceptionHandler.class,
        WebConfig.class,
        AuthInterceptor.class,
        JwtTokenProvider.class
})
class QaAndWorkspaceControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private RadarService radarService;

    @MockitoBean
    private RadarWorkspaceService radarWorkspaceService;

    @MockitoBean
    private QaService qaService;

    @Test
    void workspaceAndQaEndpointsEnforceAuthValidationAndErrorMapping() throws Exception {
        // Unauthenticated requests are rejected with 401
        mockMvc.perform(post("/api/v1/qa/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"测试问题","scope_type":"global"}
                                """))
                .andExpect(status().isUnauthorized());

        String token = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free")
        );

        RadarResponse radar = new RadarResponse(
                "rad_001", "求是网政策动态", "政策与宏观", List.of("宏观"), List.of(),
                List.of(), 0.62, true, "evt_1", null, Instant.now(), 1, 1,
                null, null, Instant.now(), Instant.now()
        );
        when(radarWorkspaceService.trackFromEvent(any(), eq("evt_1")))
                .thenReturn(new RadarTrackFromEventResponse(radar, false));

        mockMvc.perform(post("/api/v1/radars/from-event/evt_1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.already_tracked").value(false))
                .andExpect(jsonPath("$.data.radar.radar_id").value("rad_001"))
                .andExpect(jsonPath("$.data.radar.origin_cluster_id").value("evt_1"));

        when(radarWorkspaceService.getWorkspace(any(), eq("rad_001"), eq(30)))
                .thenReturn(new RadarWorkspaceResponse(
                        radar, null, null, 1, 1,
                        List.of(new RadarActivityPointDto("2026-11-26", 1)),
                        List.of()
                ));

        mockMvc.perform(get("/api/v1/radars/rad_001/workspace")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unread_count").value(1))
                .andExpect(jsonPath("$.data.activity_7d[0].date").value("2026-11-26"));

        mockMvc.perform(post("/api/v1/radars/rad_001/mark-viewed")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        verify(radarWorkspaceService).markViewed(any(), eq("rad_001"));

        when(radarWorkspaceService.generateDigest(any(), eq("rad_001"), eq(true)))
                .thenReturn(new RadarDigestResponse(
                        "dig_01", "阶段综述", List.of(), List.of(), 1, List.of("evt_1"), false, Instant.now()
                ));

        mockMvc.perform(post("/api/v1/radars/rad_001/digest")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"force":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.digest_id").value("dig_01"));

        // QA ask success
        when(qaService.ask(any(), any())).thenReturn(new QaAskResponse(
                "qa_01", "event", "evt_1", "时间节点？", "于2026年启动 [A1-S1]。",
                List.of(new QaKeyPointDto("2026年启动", "A1-S1")),
                List.of(new CitationDto("A1-S1", "art_1", "https://www.qstheory.cn/1/c.html", "求是网", "报道", "原文")),
                false, "passed", Instant.now()
        ));
        mockMvc.perform(post("/api/v1/qa/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"时间节点？","scope_type":"event","scope_id":"evt_1"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.qa_id").value("qa_01"))
                .andExpect(jsonPath("$.data.citations[0].cite_id").value("A1-S1"));

        // Validation error for blank question
        mockMvc.perform(post("/api/v1/qa/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"","scope_type":"global"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // 504 timeout mapping
        doThrow(new PulseHubException(ErrorCode.AI_TIMEOUT, "AI 分析耗时较长，请稍后重试"))
                .when(qaService).ask(any(), any());
        mockMvc.perform(post("/api/v1/qa/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"全局趋势如何？","scope_type":"global"}
                                """))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value(50401));

        // 503 budget exceeded mapping
        doThrow(new PulseHubException(ErrorCode.AI_BUDGET_EXCEEDED, "今日预算已达上限"))
                .when(qaService).ask(any(), any());
        mockMvc.perform(post("/api/v1/qa/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"全局趋势如何？","scope_type":"global"}
                                """))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(50302));

        when(qaService.listHistory(any(), eq("event"), eq("evt_1"), eq(10)))
                .thenReturn(List.of(new QaAskResponse(
                        "qa_hist_1", "event", "evt_1", "时间节点？", "昨日公布 [A1-S1]。",
                        List.of(new QaKeyPointDto("昨日公布", "A1-S1")),
                        List.of(new CitationDto("A1-S1", "art_1", "https://example.com/1", "求是网", "标题", "摘录", "evt_1")),
                        false, "passed", Instant.now()
                )));
        mockMvc.perform(get("/api/v1/qa/history")
                        .header("Authorization", "Bearer " + token)
                        .param("scope_type", "event")
                        .param("scope_id", "evt_1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].qa_id").value("qa_hist_1"))
                .andExpect(jsonPath("$.data.items[0].citations[0].event_id").value("evt_1"));

        // Library scope history (default all + specific folder) + ask
        doReturn(new QaAskResponse(
                "qa_lib_ask", "library", "all", "收藏共性？", "共有两项共性 [A1-S1]。",
                List.of(), List.of(), false, "passed", Instant.now()
        )).when(qaService).ask(any(), any());
        mockMvc.perform(post("/api/v1/qa/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"收藏共性？","scope_type":"library","scope_id":"all"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.qa_id").value("qa_lib_ask"))
                .andExpect(jsonPath("$.data.scope_type").value("library"))
                .andExpect(jsonPath("$.data.scope_id").value("all"));

        when(qaService.listHistory(any(), eq("library"), eq("all"), eq(10)))
                .thenReturn(List.of(new QaAskResponse(
                        "qa_lib_all", "library", "all", "收藏共性？", "暂无更多补充。",
                        List.of(), List.of(), true, "passed", Instant.now()
                )));
        mockMvc.perform(get("/api/v1/qa/history")
                        .header("Authorization", "Bearer " + token)
                        .param("scope_type", "library")
                        .param("scope_id", "all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].qa_id").value("qa_lib_all"))
                .andExpect(jsonPath("$.data.items[0].scope_type").value("library"))
                .andExpect(jsonPath("$.data.items[0].scope_id").value("all"));

        when(qaService.listHistory(any(), eq("library"), eq("AI前沿"), eq(10)))
                .thenReturn(List.of(new QaAskResponse(
                        "qa_lib_folder", "library", "AI前沿", "AI进展？", "共有两项进展 [A1-S1]。",
                        List.of(), List.of(), false, "passed", Instant.now()
                )));
        mockMvc.perform(get("/api/v1/qa/history")
                        .header("Authorization", "Bearer " + token)
                        .param("scope_type", "library")
                        .param("scope_id", "AI前沿"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].qa_id").value("qa_lib_folder"))
                .andExpect(jsonPath("$.data.items[0].scope_type").value("library"))
                .andExpect(jsonPath("$.data.items[0].scope_id").value("AI前沿"));
    }
}
