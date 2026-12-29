package com.pulsehub.api.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.CohesionDtos.CohesionCheckRequest;
import com.pulsehub.api.api.dto.CohesionDtos.CohesionCheckResponse;
import com.pulsehub.api.api.dto.CohesionDtos.CohesionGroupSummary;
import com.pulsehub.api.api.dto.CohesionDtos.LibraryGroupItem;
import com.pulsehub.api.api.dto.CohesionDtos.LibraryGroupSummary;
import com.pulsehub.api.api.dto.CohesionDtos.LibraryGroupsResponse;
import com.pulsehub.api.api.dto.CohesionDtos.LibrarySuggestionsResponse;
import com.pulsehub.api.api.dto.CohesionDtos.LibraryTopicGroup;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.service.EventCohesionService;
import com.pulsehub.api.service.EventQueryService;
import com.pulsehub.api.service.EventSummaryCommandService;
import com.pulsehub.api.service.LibraryService;
import com.pulsehub.api.service.MarkdownBriefRenderer;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {EventController.class, LibraryController.class})
@Import({
        GlobalExceptionHandler.class,
        WebConfig.class,
        AuthInterceptor.class,
        JwtTokenProvider.class,
        MarkdownBriefRenderer.class
})
class CohesionControllerContractTest {

    private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private EventQueryService eventQueryService;

    @MockitoBean
    private EventSummaryCommandService summaryCommandService;

    @MockitoBean
    private LibraryService libraryService;

    @MockitoBean
    private EventCohesionService eventCohesionService;

    @Test
    void cohesionCheckEnforcesAuthValidationAndSnakeCaseWireFormat() throws Exception {
        // Unauthenticated -> 401
        mockMvc.perform(post("/api/v1/events/cohesion-check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"event_ids":["evt_1","evt_2"]}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
        verify(eventCohesionService, never()).checkCohesion(any());

        String token = issueUserToken();

        // Empty event_ids -> 400
        mockMvc.perform(post("/api/v1/events/cohesion-check")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"event_ids":[]}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // > 12 event_ids -> 400
        mockMvc.perform(post("/api/v1/events/cohesion-check")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"event_ids":["e1","e2","e3","e4","e5","e6","e7","e8","e9","e10","e11","e12","e13"]}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // Valid request -> 200 with exact snake_case fields
        CohesionCheckResponse response = new CohesionCheckResponse(
                "partial",
                0.412,
                List.of(new CohesionGroupSummary(
                        "grp_1",
                        "国产GPU · 推理集群",
                        List.of("国产GPU", "推理集群"),
                        List.of("evt_1", "evt_2"),
                        0.875
                )),
                List.of("evt_3"),
                1,
                "所选事件包含多个关联主题与独立事件"
        );
        when(eventCohesionService.checkCohesion(new CohesionCheckRequest(List.of("evt_1", "evt_2", "evt_3"))))
                .thenReturn(response);

        mockMvc.perform(post("/api/v1/events/cohesion-check")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"event_ids":["evt_1","evt_2","evt_3"]}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.cohesion_level").value("partial"))
                .andExpect(jsonPath("$.data.cohesion_score").value(0.412))
                .andExpect(jsonPath("$.data.groups[0].group_id").value("grp_1"))
                .andExpect(jsonPath("$.data.groups[0].suggested_label").value("国产GPU · 推理集群"))
                .andExpect(jsonPath("$.data.groups[0].shared_keywords[0]").value("国产GPU"))
                .andExpect(jsonPath("$.data.groups[0].event_ids[0]").value("evt_1"))
                .andExpect(jsonPath("$.data.groups[0].avg_similarity").value(0.875))
                .andExpect(jsonPath("$.data.outlier_event_ids[0]").value("evt_3"))
                .andExpect(jsonPath("$.data.skipped_count").value(1))
                .andExpect(jsonPath("$.data.warning").value("所选事件包含多个关联主题与独立事件"))
                .andExpect(content().string(not(containsString("cohesionLevel"))))
                .andExpect(content().string(not(containsString("outlierEventIds"))))
                .andExpect(content().string(not(containsString("skippedCount"))));
    }

    @Test
    void libraryGroupsEnforcesAuthAndSnakeCaseWireFormat() throws Exception {
        mockMvc.perform(get("/api/v1/library/groups"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        String token = issueUserToken();
        LibraryGroupItem item1 = new LibraryGroupItem(
                "sav_1", "evt_1", "cls_1", "国产GPU集群加速训练", "导语1",
                "ai_tech", "AI专题", List.of("GPU"), List.of("国产GPU", "算力"),
                3, 88.5, NOW
        );
        LibraryGroupItem outlier = new LibraryGroupItem(
                "sav_2", "evt_2", "cls_2", "南美咖啡豆减产", null,
                "business_industry", "默认收藏", List.of(), List.of("咖啡豆"),
                1, 61.0, NOW
        );
        when(eventCohesionService.listLibraryGroups(eq("usr_001"), eq("AI专题")))
                .thenReturn(new LibraryGroupsResponse(
                        List.of(new LibraryTopicGroup(
                                "grp_1", "国产GPU · 算力", List.of("国产GPU", "算力"), 0.84, List.of(item1)
                        )),
                        List.of(outlier),
                        new LibraryGroupSummary(2, 1, 1, 1)
                ));

        mockMvc.perform(get("/api/v1/library/groups")
                        .param("folder", "AI专题")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.groups[0].group_id").value("grp_1"))
                .andExpect(jsonPath("$.data.groups[0].suggested_label").value("国产GPU · 算力"))
                .andExpect(jsonPath("$.data.groups[0].shared_keywords[0]").value("国产GPU"))
                .andExpect(jsonPath("$.data.groups[0].avg_similarity").value(0.84))
                .andExpect(jsonPath("$.data.groups[0].items[0].saved_id").value("sav_1"))
                .andExpect(jsonPath("$.data.groups[0].items[0].event_id").value("evt_1"))
                .andExpect(jsonPath("$.data.groups[0].items[0].cluster_id").value("cls_1"))
                .andExpect(jsonPath("$.data.groups[0].items[0].summary_lead").value("导语1"))
                .andExpect(jsonPath("$.data.groups[0].items[0].channel_key").value("ai_tech"))
                .andExpect(jsonPath("$.data.groups[0].items[0].suggested_tags[0]").value("国产GPU"))
                .andExpect(jsonPath("$.data.groups[0].items[0].source_count").value(3))
                .andExpect(jsonPath("$.data.groups[0].items[0].heat_score").value(88.5))
                .andExpect(jsonPath("$.data.groups[0].items[0].updated_at").value("2026-12-30T00:00:00Z"))
                .andExpect(jsonPath("$.data.outliers[0].saved_id").value("sav_2"))
                .andExpect(jsonPath("$.data.summary.total_events").value(2))
                .andExpect(jsonPath("$.data.summary.grouped_events").value(1))
                .andExpect(jsonPath("$.data.summary.group_count").value(1))
                .andExpect(jsonPath("$.data.summary.outlier_count").value(1))
                .andExpect(content().string(not(containsString("suggestedTags"))))
                .andExpect(content().string(not(containsString("totalEvents"))));
    }

    @Test
    void librarySuggestionsEnforcesAuth400404AndSnakeCaseWireFormat() throws Exception {
        mockMvc.perform(get("/api/v1/library/suggestions").param("event_id", "evt_1"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        String token = issueUserToken();

        // Missing event_id query param -> 400
        mockMvc.perform(get("/api/v1/library/suggestions")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        // Missing/blocked event -> 404 with zero title leakage
        when(eventCohesionService.suggestForEvent("usr_001", "evt_blocked"))
                .thenThrow(new PulseHubException(ErrorCode.EVENT_NOT_FOUND));
        mockMvc.perform(get("/api/v1/library/suggestions")
                        .param("event_id", "evt_blocked")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(content().string(not(containsString("secret_title"))));

        // Valid request -> 200 snake_case
        when(eventCohesionService.suggestForEvent("usr_001", "evt_1"))
                .thenReturn(new LibrarySuggestionsResponse(
                        "evt_1",
                        "AI算力跟踪",
                        "与该分组内 2 条收藏相关（高度相似事件脉络）",
                        List.of("DeepSeek", "GPU")
                ));
        mockMvc.perform(get("/api/v1/library/suggestions")
                        .param("event_id", "evt_1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.event_id").value("evt_1"))
                .andExpect(jsonPath("$.data.suggested_folder").value("AI算力跟踪"))
                .andExpect(jsonPath("$.data.suggested_folder_reason").value("与该分组内 2 条收藏相关（高度相似事件脉络）"))
                .andExpect(jsonPath("$.data.suggested_tags[0]").value("DeepSeek"))
                .andExpect(content().string(not(containsString("suggestedFolder"))))
                .andExpect(content().string(not(containsString("suggestedTags"))));
    }

    private String issueUserToken() {
        return jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free")
        );
    }
}
