package com.pulsehub.api.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.ReportTemplateDtos.DeleteReportTemplateResponse;
import com.pulsehub.api.api.dto.ReportTemplateDtos.ReportTemplateItem;
import com.pulsehub.api.api.dto.ReportTemplateDtos.ReportTemplateListResponse;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.service.IntelReportService;
import com.pulsehub.api.service.ReportTemplateService;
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
        ReportTemplateController.class,
        IntelReportController.class
})
@Import({
        GlobalExceptionHandler.class,
        WebConfig.class,
        AuthInterceptor.class,
        JwtTokenProvider.class
})
class ReportTemplateControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private ReportTemplateService templateService;

    @MockitoBean
    private IntelReportService reportService;

    @Test
    void templateEndpointsRouteCleanlyWithoutCollidingWithReportIdAndReturnSnakeCase() throws Exception {
        mockMvc.perform(get("/api/v1/reports/templates"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        String token = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_1", "alice@example.com", "user", "pro"));
        Instant now = Instant.parse("2026-12-24T08:00:00Z");
        ReportTemplateItem item = new ReportTemplateItem(
                "tpl_abc", "供应链框架", "关注上游变化",
                List.of("产能动态", "价格变化"), "客观中立", "关注交付周期", now, now
        );

        when(templateService.listTemplates(any())).thenReturn(new ReportTemplateListResponse(List.of(item)));
        when(templateService.createTemplate(any(), any())).thenReturn(item);
        when(templateService.updateTemplate(any(), eq("tpl_abc"), any())).thenReturn(item);
        when(templateService.deleteTemplate(any(), eq("tpl_abc")))
                .thenReturn(new DeleteReportTemplateResponse(true, "tpl_abc"));

        mockMvc.perform(get("/api/v1/reports/templates")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].template_id").value("tpl_abc"))
                .andExpect(jsonPath("$.data.items[0].tone_guide").value("客观中立"))
                .andExpect(jsonPath("$.data.items[0].default_focus_note").value("关注交付周期"));

        mockMvc.perform(post("/api/v1/reports/templates")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"供应链框架","description":"关注上游变化","sections":["产能动态","价格变化"],"tone_guide":"客观中立","default_focus_note":"关注交付周期"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.template_id").value("tpl_abc"));

        mockMvc.perform(patch("/api/v1/reports/templates/tpl_abc")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"供应链框架\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.template_id").value("tpl_abc"));

        mockMvc.perform(delete("/api/v1/reports/templates/tpl_abc")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(true))
                .andExpect(jsonPath("$.data.template_id").value("tpl_abc"));
    }
}
