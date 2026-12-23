package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.ReportTemplateDtos.CreateReportTemplateRequest;
import com.pulsehub.api.api.dto.ReportTemplateDtos.DeleteReportTemplateResponse;
import com.pulsehub.api.api.dto.ReportTemplateDtos.ReportTemplateItem;
import com.pulsehub.api.api.dto.ReportTemplateDtos.ReportTemplateListResponse;
import com.pulsehub.api.api.dto.ReportTemplateDtos.UpdateReportTemplateRequest;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.ReportTemplateDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.repository.ReportTemplateRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Manages user-defined custom AI intelligence report templates with Fail-Closed
 * sensitive-word and investment-advice validation.
 */
@Service
public class ReportTemplateService {

    public static final int MAX_TEMPLATES_PER_USER = 20;
    public static final int MIN_NAME_LENGTH = 2;
    public static final int MAX_NAME_LENGTH = 40;
    public static final int MAX_DESCRIPTION_LENGTH = 120;
    public static final int MIN_SECTIONS = 2;
    public static final int MAX_SECTIONS = 6;
    public static final int MIN_SECTION_LENGTH = 2;
    public static final int MAX_SECTION_LENGTH = 30;
    public static final int MAX_TONE_GUIDE_LENGTH = 200;
    public static final int MAX_DEFAULT_FOCUS_NOTE_LENGTH = 300;

    private final ReportTemplateRepository templateRepository;
    private final UserRepository userRepository;
    private final ComplianceLexiconService complianceLexiconService;
    private final SecureRandom secureRandom = new SecureRandom();

    @Autowired
    public ReportTemplateService(
            ReportTemplateRepository templateRepository,
            ObjectProvider<UserRepository> userRepositoryProvider,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                templateRepository,
                userRepositoryProvider != null ? userRepositoryProvider.getIfAvailable() : null,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null
        );
    }

    public ReportTemplateService(
            ReportTemplateRepository templateRepository,
            UserRepository userRepository,
            ComplianceLexiconService complianceLexiconService
    ) {
        this.templateRepository = templateRepository;
        this.userRepository = userRepository;
        this.complianceLexiconService = complianceLexiconService;
    }

    public ReportTemplateListResponse listTemplates(AuthenticatedUser user) {
        List<ReportTemplateItem> items = templateRepository
                .findByUserIdOrderByUpdatedAtDesc(user.userId())
                .stream()
                .map(ReportTemplateService::toItem)
                .toList();
        return new ReportTemplateListResponse(items);
    }

    public ReportTemplateItem createTemplate(AuthenticatedUser user, CreateReportTemplateRequest request) {
        if (request == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "request body is required");
        }
        if (templateRepository.countByUserId(user.userId()) >= MAX_TEMPLATES_PER_USER) {
            throw new PulseHubException(
                    ErrorCode.QUOTA_EXCEEDED,
                    "每位用户最多可创建 " + MAX_TEMPLATES_PER_USER + " 套自定义研报模板"
            );
        }

        DynamicRulesSnapshot rules = dynamicRules();
        String name = normalizeRequiredName(request.name());
        String description = normalizeOptionalText(request.description(), MAX_DESCRIPTION_LENGTH, "description");
        List<String> sections = normalizeSections(request.sections());
        String toneGuide = normalizeOptionalText(request.toneGuide(), MAX_TONE_GUIDE_LENGTH, "tone_guide");
        String defaultFocusNote = normalizeOptionalText(
                request.defaultFocusNote(), MAX_DEFAULT_FOCUS_NOTE_LENGTH, "default_focus_note");

        validateTemplateSafety(name, description, sections, toneGuide, defaultFocusNote, rules);

        Instant now = Instant.now();
        ReportTemplateDocument doc = new ReportTemplateDocument(
                null,
                "tpl_" + randomHex(6),
                user.userId(),
                resolveWorkspaceId(user),
                name,
                description,
                sections,
                toneGuide,
                defaultFocusNote,
                now,
                now,
                ReportTemplateDocument.CURRENT_SCHEMA_VERSION
        );
        return toItem(templateRepository.save(doc));
    }

    public ReportTemplateItem updateTemplate(
            AuthenticatedUser user,
            String templateId,
            UpdateReportTemplateRequest request
    ) {
        if (request == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "request body is required");
        }
        ReportTemplateDocument existing = requireOwnedTemplate(user.userId(), templateId);
        DynamicRulesSnapshot rules = dynamicRules();

        String name = request.name() != null ? normalizeRequiredName(request.name()) : existing.name();
        String description = request.description() != null
                ? normalizeOptionalText(request.description(), MAX_DESCRIPTION_LENGTH, "description")
                : existing.description();
        List<String> sections = request.sections() != null
                ? normalizeSections(request.sections())
                : existing.sections();
        String toneGuide = request.toneGuide() != null
                ? normalizeOptionalText(request.toneGuide(), MAX_TONE_GUIDE_LENGTH, "tone_guide")
                : existing.toneGuide();
        String defaultFocusNote = request.defaultFocusNote() != null
                ? normalizeOptionalText(request.defaultFocusNote(), MAX_DEFAULT_FOCUS_NOTE_LENGTH, "default_focus_note")
                : existing.defaultFocusNote();

        validateTemplateSafety(name, description, sections, toneGuide, defaultFocusNote, rules);

        ReportTemplateDocument updated = new ReportTemplateDocument(
                existing.id(),
                existing.templateId(),
                existing.userId(),
                existing.workspaceId(),
                name,
                description,
                sections,
                toneGuide,
                defaultFocusNote,
                existing.createdAt(),
                Instant.now(),
                existing.schemaVersion() != null
                        ? existing.schemaVersion()
                        : ReportTemplateDocument.CURRENT_SCHEMA_VERSION
        );
        return toItem(templateRepository.save(updated));
    }

    public DeleteReportTemplateResponse deleteTemplate(AuthenticatedUser user, String templateId) {
        ReportTemplateDocument existing = requireOwnedTemplate(user.userId(), templateId);
        templateRepository.delete(existing);
        return new DeleteReportTemplateResponse(true, existing.templateId());
    }

    public static void validateTemplateSafety(
            String name,
            String description,
            List<String> sections,
            String toneGuide,
            String defaultFocusNote,
            DynamicRulesSnapshot rules
    ) {
        assertFieldAllowed(name, "模板名称", rules);
        assertFieldAllowed(description, "模板说明", rules);
        if (sections != null) {
            for (String section : sections) {
                assertFieldAllowed(section, "章节标题", rules);
            }
        }
        assertFieldAllowed(toneGuide, "分析口径", rules);
        assertFieldAllowed(defaultFocusNote, "默认关注重点", rules);
    }

    public static void assertFieldAllowed(String text, String fieldLabel, DynamicRulesSnapshot rules) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(text, rules)) {
            throw new PulseHubException(
                    ErrorCode.CONTENT_MODERATION_BLOCKED,
                    "输入内容「" + fieldLabel + "」包含受限或违规词汇，请修改后重试"
            );
        }
        if (BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(text, rules)) {
            throw new PulseHubException(
                    ErrorCode.SAFETY_BLOCKED,
                    "输入内容「" + fieldLabel + "」包含投资建议类表述，请保持客观中立"
            );
        }
    }

    private ReportTemplateDocument requireOwnedTemplate(String userId, String templateId) {
        if (templateId == null || templateId.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "template_id is required");
        }
        return templateRepository.findByTemplateIdAndUserId(templateId.trim(), userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "report template not found"));
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private String resolveWorkspaceId(AuthenticatedUser user) {
        if (userRepository == null) {
            return user.userId();
        }
        return userRepository.findByUserId(user.userId())
                .map(UserDocument::workspaceId)
                .filter(id -> id != null && !id.isBlank())
                .orElse(user.userId());
    }

    private String randomHex(int byteLength) {
        byte[] bytes = new byte[byteLength];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String normalizeRequiredName(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.length() < MIN_NAME_LENGTH || trimmed.length() > MAX_NAME_LENGTH) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "name length must be between " + MIN_NAME_LENGTH + " and " + MAX_NAME_LENGTH + " characters"
            );
        }
        return trimmed;
    }

    private static String normalizeOptionalText(String raw, int maxLen, String fieldName) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    fieldName + " must not exceed " + maxLen + " characters"
            );
        }
        return trimmed;
    }

    private static List<String> normalizeSections(List<String> rawSections) {
        if (rawSections == null || rawSections.isEmpty()) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "sections must contain " + MIN_SECTIONS + " to " + MAX_SECTIONS + " headings"
            );
        }
        LinkedHashSet<String> deduped = new LinkedHashSet<>();
        for (String raw : rawSections) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String trimmed = raw.trim();
            if (trimmed.length() < MIN_SECTION_LENGTH || trimmed.length() > MAX_SECTION_LENGTH) {
                throw new PulseHubException(
                        ErrorCode.BAD_REQUEST,
                        "each section heading must be between " + MIN_SECTION_LENGTH + " and " + MAX_SECTION_LENGTH + " characters"
                );
            }
            deduped.add(trimmed);
        }
        if (deduped.size() < MIN_SECTIONS || deduped.size() > MAX_SECTIONS) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "sections must contain " + MIN_SECTIONS + " to " + MAX_SECTIONS + " distinct headings"
            );
        }
        return List.copyOf(deduped);
    }

    public static ReportTemplateItem toItem(ReportTemplateDocument doc) {
        return new ReportTemplateItem(
                doc.templateId(),
                doc.name(),
                doc.description(),
                doc.sections() != null ? List.copyOf(doc.sections()) : List.of(),
                doc.toneGuide(),
                doc.defaultFocusNote(),
                doc.createdAt(),
                doc.updatedAt()
        );
    }
}
