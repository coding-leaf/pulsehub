package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.ReportTemplateDtos.CreateReportTemplateRequest;
import com.pulsehub.api.api.dto.ReportTemplateDtos.DeleteReportTemplateResponse;
import com.pulsehub.api.api.dto.ReportTemplateDtos.ReportTemplateItem;
import com.pulsehub.api.api.dto.ReportTemplateDtos.ReportTemplateListResponse;
import com.pulsehub.api.api.dto.ReportTemplateDtos.UpdateReportTemplateRequest;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.ReportTemplateDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.repository.ReportTemplateRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ReportTemplateServiceTest {

    private ReportTemplateRepository templateRepository;
    private UserRepository userRepository;
    private ReportTemplateService service;
    private final AuthenticatedUser user = new AuthenticatedUser("usr_1", "alice@pulsehub.local", "user", "pro");

    @BeforeEach
    void setUp() {
        templateRepository = mock(ReportTemplateRepository.class);
        userRepository = mock(UserRepository.class);
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(new UserDocument(
                "m1", "usr_1", "ws_1", "alice@pulsehub.local", "Alice", "hash",
                "user", "pro", List.of(), null, "active", Instant.now(), Instant.now(), "1.0"
        )));
        when(templateRepository.save(any(ReportTemplateDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        service = new ReportTemplateService(templateRepository, userRepository, null);
    }

    @Test
    void crudWorksWithSectionDeduplicationAndOwnership() {
        when(templateRepository.countByUserId("usr_1")).thenReturn(0L);

        ReportTemplateItem created = service.createTemplate(user, new CreateReportTemplateRequest(
                "  芯片周度框架  ",
                "聚焦产能与设备交付",
                List.of("产能与良率", " ", "产能与良率", "核心厂商动态", "供应链观察"),
                "保持客观中立，优先引用公开披露数据",
                "重点追踪晶圆代工与封装变化"
        ));

        assertThat(created.templateId()).startsWith("tpl_");
        assertThat(created.name()).isEqualTo("芯片周度框架");
        assertThat(created.sections()).containsExactly("产能与良率", "核心厂商动态", "供应链观察");
        assertThat(created.toneGuide()).isEqualTo("保持客观中立，优先引用公开披露数据");
        assertThat(created.defaultFocusNote()).isEqualTo("重点追踪晶圆代工与封装变化");

        ReportTemplateDocument stored = new ReportTemplateDocument(
                "m_tpl", created.templateId(), "usr_1", "ws_1",
                created.name(), created.description(), created.sections(),
                created.toneGuide(), created.defaultFocusNote(),
                created.createdAt(), created.updatedAt(), "1.0"
        );
        when(templateRepository.findByUserIdOrderByUpdatedAtDesc("usr_1")).thenReturn(List.of(stored));
        ReportTemplateListResponse list = service.listTemplates(user);
        assertThat(list.items()).hasSize(1);
        assertThat(list.items().get(0).templateId()).isEqualTo(created.templateId());

        when(templateRepository.findByTemplateIdAndUserId(created.templateId(), "usr_1"))
                .thenReturn(Optional.of(stored));
        ReportTemplateItem updated = service.updateTemplate(user, created.templateId(), new UpdateReportTemplateRequest(
                "半导体供应链周报", null, List.of("行业概况", "政策动态"), "简洁客观", null
        ));
        assertThat(updated.name()).isEqualTo("半导体供应链周报");
        assertThat(updated.sections()).containsExactly("行业概况", "政策动态");
        assertThat(updated.description()).isEqualTo("聚焦产能与设备交付");

        DeleteReportTemplateResponse deleted = service.deleteTemplate(user, created.templateId());
        assertThat(deleted.deleted()).isTrue();
        assertThat(deleted.templateId()).isEqualTo(created.templateId());
        verify(templateRepository).delete(stored);

        // Non-owned lookup returns NOT_FOUND
        when(templateRepository.findByTemplateIdAndUserId("tpl_other", "usr_1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.deleteTemplate(user, "tpl_other"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void enforcesMaxLimitAndFieldBounds() {
        when(templateRepository.countByUserId("usr_1")).thenReturn(20L);
        assertThatThrownBy(() -> service.createTemplate(user, new CreateReportTemplateRequest(
                "第21个模板", null, List.of("章节一", "章节二"), null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.QUOTA_EXCEEDED);
        verify(templateRepository, never()).save(any());

        when(templateRepository.countByUserId("usr_1")).thenReturn(1L);
        // Too few sections after deduplication
        assertThatThrownBy(() -> service.createTemplate(user, new CreateReportTemplateRequest(
                "无效模板", null, List.of("重复标题", " 重复标题 "), null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Too many sections (>6)
        assertThatThrownBy(() -> service.createTemplate(user, new CreateReportTemplateRequest(
                "超长模板", null,
                List.of("章节1", "章节2", "章节3", "章节4", "章节5", "章节6", "章节7"),
                null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Name too short
        assertThatThrownBy(() -> service.createTemplate(user, new CreateReportTemplateRequest(
                "A", null, List.of("章节一", "章节二"), null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Unified default_focus_note cap: 400 allowed, 401 rejected
        String focus400 = "关".repeat(400);
        ReportTemplateItem ok400 = service.createTemplate(user, new CreateReportTemplateRequest(
                "边界模板", null, List.of("章节一", "章节二"), null, focus400
        ));
        assertThat(ok400.defaultFocusNote()).hasSize(400);

        assertThatThrownBy(() -> service.createTemplate(user, new CreateReportTemplateRequest(
                "超长关注模板", null, List.of("章节一", "章节二"), null, "关".repeat(401)
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void blocksSensitiveTermsAndInvestmentAdviceAcrossAllFields() {
        when(templateRepository.countByUserId("usr_1")).thenReturn(0L);

        // Sensitive Tier-1 term in name
        assertThatThrownBy(() -> service.createTemplate(user, new CreateReportTemplateRequest(
                "台.独观察", null, List.of("章节一", "章节二"), null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // Tier-2 leader name in section heading
        assertThatThrownBy(() -> service.createTemplate(user, new CreateReportTemplateRequest(
                "合规模板", null, List.of("习近平讲话", "政策解读"), null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // Investment advice in tone_guide
        assertThatThrownBy(() -> service.createTemplate(user, new CreateReportTemplateRequest(
                "财经跟踪", null, List.of("行业动态", "数据变化"), "建议买入并满仓抄底龙头股", null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SAFETY_BLOCKED);

        // Investment advice in default_focus_note
        assertThatThrownBy(() -> service.createTemplate(user, new CreateReportTemplateRequest(
                "财经跟踪", null, List.of("行业动态", "数据变化"), "客观中立", "预测目标价并给出止盈点"
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SAFETY_BLOCKED);

        verify(templateRepository, never()).save(any());
    }
}
