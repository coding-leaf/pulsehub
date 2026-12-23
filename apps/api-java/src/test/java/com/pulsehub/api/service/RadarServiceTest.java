package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.RadarPatchRequest;
import com.pulsehub.api.api.dto.RadarUpsertRequest;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.messaging.RadarSyncPayload;
import com.pulsehub.api.messaging.RadarSyncPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RadarServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void createRadarPublishesSnakeCaseSyncEnvelopeAndEnforcesBetaFreeLimit() throws Exception {
        RadarRuleRepository repo = mock(RadarRuleRepository.class);
        QuotaService quotaService = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        RadarSyncPublisher publisher = mock(RadarSyncPublisher.class);
        RadarService service = new RadarService(repo, quotaService, limiter, publisher, objectMapper);

        AuthenticatedUser user = new AuthenticatedUser("usr_1", "a@b.com", "user", "beta_free");
        when(quotaService.getRadarLimit("beta_free")).thenReturn(10);
        when(repo.countByUserId("usr_1")).thenReturn(2L);
        when(repo.save(any(RadarRuleDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        var created = service.createRadar(user, new RadarUpsertRequest(
                "国产核电", "关注核电项目", List.of("核电", "核电 "), List.of("中广核"), List.of("business_industry"), 0.65, true
        ));

        assertThat(created.keywords()).containsExactly("核电");
        ArgumentCaptor<StreamEnvelope> envCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(publisher).publishRadarSync(envCaptor.capture());

        StreamEnvelope envelope = envCaptor.getValue();
        assertThat(envelope.eventType()).isEqualTo("radar.upserted");
        assertThat(envelope.schemaVersion()).isEqualTo("1.0");
        RadarSyncPayload syncPayload = objectMapper.readValue(envelope.payload(), RadarSyncPayload.class);
        assertThat(syncPayload.radarId()).isEqualTo(created.radarId());
        assertThat(syncPayload.userId()).isEqualTo("usr_1");
        assertThat(syncPayload.enabled()).isTrue();

        when(repo.countByUserId("usr_1")).thenReturn(10L);
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "超出上限", "关注芯片产业链", List.of("芯片"), null, null, null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.QUOTA_EXCEEDED);
    }

    @Test
    void updateAndDeleteEnforceUserOwnershipAndPublishDeletedEvent() throws Exception {
        RadarRuleRepository repo = mock(RadarRuleRepository.class);
        QuotaService quotaService = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        RadarSyncPublisher publisher = mock(RadarSyncPublisher.class);
        RadarService service = new RadarService(repo, quotaService, limiter, publisher, objectMapper);

        when(repo.findByRadarIdAndUserId("rad_other", "usr_1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateRadar("usr_1", "rad_other", new RadarPatchRequest(
                "hack", null, null, null, null, null, null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);

        RadarRuleDocument owned = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "AI 雷达", List.of("AI"), List.of(),
                "AI 动态", List.of(), null, 0.62, true, null, Instant.now(), Instant.now(), "0.3"
        );
        when(repo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(owned));

        service.deleteRadar("usr_1", "rad_1");
        verify(repo).delete(owned);

        ArgumentCaptor<StreamEnvelope> envCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(publisher).publishRadarSync(envCaptor.capture());
        assertThat(envCaptor.getValue().eventType()).isEqualTo("radar.deleted");
        RadarSyncPayload deletedPayload = objectMapper.readValue(envCaptor.getValue().payload(), RadarSyncPayload.class);
        assertThat(deletedPayload.enabled()).isFalse();
    }

    @Test
    void createRadarRejectsLeaderNameAndFragmentAndToResponseSanitizesLegacyRules() {
        RadarRuleRepository repo = mock(RadarRuleRepository.class);
        QuotaService quotaService = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        RadarSyncPublisher publisher = mock(RadarSyncPublisher.class);
        RadarService service = new RadarService(repo, quotaService, limiter, publisher, objectMapper);
        AuthenticatedUser user = new AuthenticatedUser("usr_1", "a@b.com", "user", "beta_free");

        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "习近平政策追踪", "关注最新动态", List.of("政策"), List.of(), List.of(), 0.62, true
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "普通名称", "关注最新动态", List.of("近平"), List.of(), List.of(), 0.62, true
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        RadarRuleDocument legacy = new RadarRuleDocument(
                "id_legacy", "rad_legacy", "usr_1", "usr_1",
                "习近平专题雷达", List.of("习近平", "芯片"), List.of("习近平"),
                "追踪习近平重要讲话", List.of("policy_macro"), null, 0.62, true,
                null, Instant.now(), Instant.now(), "1.0"
        );
        var response = RadarService.toResponse(legacy);
        assertThat(response.name()).doesNotContain("习近平").contains("国家领导人");
        assertThat(response.semanticQuery()).doesNotContain("习近平").contains("国家领导人");
        assertThat(response.keywords()).containsExactly("国家领导人", "芯片");
        assertThat(response.entities()).containsExactly("国家领导人");
    }

    @Test
    void createAndUpdatePersistNoiseFiltersAndRejectBlockedExcludeKeywordsOrOversizedLists() throws Exception {
        RadarRuleRepository repo = mock(RadarRuleRepository.class);
        QuotaService quotaService = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        RadarSyncPublisher publisher = mock(RadarSyncPublisher.class);
        RadarService service = new RadarService(repo, quotaService, limiter, publisher, objectMapper);
        AuthenticatedUser user = new AuthenticatedUser("usr_1", "a@b.com", "user", "beta_free");

        when(quotaService.getRadarLimit("beta_free")).thenReturn(10);
        when(repo.countByUserId("usr_1")).thenReturn(0L);
        when(repo.save(any(RadarRuleDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        var created = service.createRadar(user, new RadarUpsertRequest(
                "芯片追踪", "关注晶圆代工", List.of("芯片"), List.of("台积电"), List.of("ai_tech"),
                0.62, true, List.of(), false, "08:00",
                List.of("广告", "广告 "), List.of("新华社", "路透社"), List.of("八卦快讯")
        ));
        assertThat(created.excludeKeywords()).containsExactly("广告");
        assertThat(created.includeSources()).containsExactly("新华社", "路透社");
        assertThat(created.excludeSources()).containsExactly("八卦快讯");

        ArgumentCaptor<StreamEnvelope> envCaptor = ArgumentCaptor.forClass(StreamEnvelope.class);
        verify(publisher).publishRadarSync(envCaptor.capture());
        RadarSyncPayload sync = objectMapper.readValue(envCaptor.getValue().payload(), RadarSyncPayload.class);
        assertThat(sync.excludeKeywords()).containsExactly("广告");
        assertThat(sync.includeSources()).containsExactly("新华社", "路透社");
        assertThat(sync.excludeSources()).containsExactly("八卦快讯");

        // Update only exclude_keywords resets sync_status to pending
        RadarRuleDocument synced = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "芯片追踪",
                List.of("芯片"), List.of("台积电"), List.of("广告"), List.of("新华社"), List.of(),
                "关注晶圆代工", List.of("ai_tech"), 100L, 0.62, true, null, null, null, null,
                false, "08:00", null, List.of(), "synced", Instant.now(), Instant.now(), Instant.now(), "1.0"
        );
        when(repo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(synced));
        var patched = service.updateRadar("usr_1", "rad_1", new RadarPatchRequest(
                null, null, null, null, null, null, null, null, null, null,
                List.of("招聘"), null, null
        ));
        assertThat(patched.excludeKeywords()).containsExactly("招聘");
        assertThat(patched.includeSources()).containsExactly("新华社");
        assertThat(patched.syncStatus()).isEqualTo("pending");

        // Blocked word in exclude_keywords rejected
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "正常名", "正常描述", List.of("科技"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", List.of("台.独"), List.of(), List.of()
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // Oversized exclude_keywords (>20) rejected
        List<String> tooManyExcludes = java.util.stream.IntStream.rangeClosed(1, 21)
                .mapToObj(i -> "排除词" + i).toList();
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "正常名", "正常描述", List.of("科技"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", tooManyExcludes, List.of(), List.of()
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void reportScheduleValidationAndScheduleOnlyPatchDoesNotResetSyncStatus() {
        RadarRuleRepository repo = mock(RadarRuleRepository.class);
        QuotaService quotaService = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        RadarSyncPublisher publisher = mock(RadarSyncPublisher.class);
        RadarService service = new RadarService(repo, quotaService, limiter, publisher, objectMapper);
        AuthenticatedUser user = new AuthenticatedUser("usr_1", "a@b.com", "user", "pro");

        when(quotaService.getRadarLimit("pro")).thenReturn(50);
        when(repo.countByUserId("usr_1")).thenReturn(0L);
        when(repo.save(any(RadarRuleDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        // Invalid frequency rejected
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "定时雷达", "芯片动态", List.of("芯片"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", List.of(), List.of(), List.of(),
                true, "monthly", "09:00", "weekly_brief", null, false
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Custom template without template_id when schedule enabled rejected
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "定时雷达", "芯片动态", List.of("芯片"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", List.of(), List.of(), List.of(),
                true, "weekly_monday", "09:00", "custom", null, false
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Schedule-only patch preserves sync_status=synced
        Instant syncedAt = Instant.now();
        RadarRuleDocument synced = new RadarRuleDocument(
                "id1", "rad_1", "usr_1", "usr_1", "芯片追踪",
                List.of("芯片"), List.of(), List.of(), List.of(), List.of(),
                "芯片动态", List.of("ai_tech"), 100L, 0.62, true, null, null, null, null,
                false, "08:00", null, List.of(), "synced", syncedAt, syncedAt, syncedAt, "1.0"
        );
        when(repo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(synced));
        var patched = service.updateRadar("usr_1", "rad_1", new RadarPatchRequest(
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, true, "daily", "09:30", "competitor_watch", null, true
        ));
        assertThat(patched.syncStatus()).isEqualTo("synced");
        assertThat(patched.lastSyncedAt()).isEqualTo(syncedAt);
        assertThat(patched.reportScheduleEnabled()).isTrue();
        assertThat(patched.reportScheduleFrequency()).isEqualTo("daily");
        assertThat(patched.reportScheduleTime()).isEqualTo("09:30");
        assertThat(patched.reportScheduleTemplateType()).isEqualTo("competitor_watch");
        assertThat(patched.reportScheduleNotifyExternal()).isTrue();
    }

    @Test
    void reportSchedulePersonalizationValidationComplianceAndSanitization() {
        RadarRuleRepository repo = mock(RadarRuleRepository.class);
        QuotaService quotaService = mock(QuotaService.class);
        SlidingWindowRateLimiter limiter = mock(SlidingWindowRateLimiter.class);
        RadarSyncPublisher publisher = mock(RadarSyncPublisher.class);
        RadarService service = new RadarService(repo, quotaService, limiter, publisher, objectMapper);
        AuthenticatedUser user = new AuthenticatedUser("usr_1", "a@b.com", "user", "pro");

        when(quotaService.getRadarLimit("pro")).thenReturn(50);
        when(repo.countByUserId("usr_1")).thenReturn(0L);
        when(repo.save(any(RadarRuleDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        // Invalid writing_style
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "定时雷达", "芯片动态", List.of("芯片"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", List.of(), List.of(), List.of(),
                true, "weekly_monday", "09:00", "weekly_brief", null, false,
                "invalid_style", "standard", null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Invalid length_tier
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "定时雷达", "芯片动态", List.of("芯片"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", List.of(), List.of(), List.of(),
                true, "weekly_monday", "09:00", "weekly_brief", null, false,
                "analyst", "huge", null
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Custom style note > 200 chars
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "定时雷达", "芯片动态", List.of("芯片"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", List.of(), List.of(), List.of(),
                true, "weekly_monday", "09:00", "weekly_brief", null, false,
                "analyst", "deep", "x".repeat(201)
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Sensitive custom style note
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "定时雷达", "芯片动态", List.of("芯片"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", List.of(), List.of(), List.of(),
                true, "weekly_monday", "09:00", "weekly_brief", null, false,
                "analyst", "deep", "采用台.独表述"
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.CONTENT_MODERATION_BLOCKED);

        // Investment advice in custom style note
        assertThatThrownBy(() -> service.createRadar(user, new RadarUpsertRequest(
                "定时雷达", "芯片动态", List.of("芯片"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", List.of(), List.of(), List.of(),
                true, "weekly_monday", "09:00", "weekly_brief", null, false,
                "analyst", "deep", "请直接给出建议买入标的"
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SAFETY_BLOCKED);

        // Valid create + patch preserves sync_status=synced + clear via blank string
        var created = service.createRadar(user, new RadarUpsertRequest(
                "定时雷达", "芯片动态", List.of("芯片"), List.of(), List.of(), 0.62, true,
                List.of(), false, "08:00", List.of(), List.of(), List.of(),
                true, "weekly_monday", "09:00", "weekly_brief", null, false,
                "ANALYST", "DEEP", "侧重数据对比"
        ));
        assertThat(created.reportScheduleWritingStyle()).isEqualTo("analyst");
        assertThat(created.reportScheduleLengthTier()).isEqualTo("deep");
        assertThat(created.reportScheduleCustomStyleNote()).isEqualTo("侧重数据对比");

        Instant syncedAt = Instant.now();
        RadarRuleDocument synced = new RadarRuleDocument(
                "id1", "rad_p1", "usr_1", "usr_1", "定时雷达",
                List.of("芯片"), List.of(), List.of(), List.of(), List.of(),
                "芯片动态", List.of(), 100L, 0.62, true, null, null, null, null,
                false, "08:00", null, List.of(), "synced", syncedAt, syncedAt, syncedAt, "1.0",
                true, "weekly_monday", "09:00", "weekly_brief", null, false, null,
                "analyst", "deep", "侧重数据对比"
        );
        when(repo.findByRadarIdAndUserId("rad_p1", "usr_1")).thenReturn(Optional.of(synced));
        var patched = service.updateRadar("usr_1", "rad_p1", new RadarPatchRequest(
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null,
                " ", "concise", "  "
        ));
        assertThat(patched.syncStatus()).isEqualTo("synced");
        assertThat(patched.reportScheduleWritingStyle()).isNull();
        assertThat(patched.reportScheduleLengthTier()).isEqualTo("concise");
        assertThat(patched.reportScheduleCustomStyleNote()).isNull();

        // Patch rejects investment advice
        assertThatThrownBy(() -> service.updateRadar("usr_1", "rad_p1", new RadarPatchRequest(
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null,
                null, null, "强烈推荐买入半导体"
        )))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SAFETY_BLOCKED);

        // toResponse sanitizes legacy custom style note
        RadarRuleDocument legacyLeader = new RadarRuleDocument(
                "id2", "rad_leg", "usr_1", "usr_1", "定时雷达",
                List.of("芯片"), List.of(), List.of(), List.of(), List.of(),
                "芯片动态", List.of(), 100L, 0.62, true, null, null, null, null,
                false, "08:00", null, List.of(), "synced", syncedAt, syncedAt, syncedAt, "1.0",
                true, "weekly_monday", "09:00", "weekly_brief", null, false, null,
                "plain", "standard", "按习近平讲话精神总结"
        );
        assertThat(RadarService.toResponse(legacyLeader).reportScheduleCustomStyleNote())
                .doesNotContain("习近平");

        RadarRuleDocument legacyBlocked = new RadarRuleDocument(
                "id3", "rad_blk", "usr_1", "usr_1", "定时雷达",
                List.of("芯片"), List.of(), List.of(), List.of(), List.of(),
                "芯片动态", List.of(), 100L, 0.62, true, null, null, null, null,
                false, "08:00", null, List.of(), "synced", syncedAt, syncedAt, syncedAt, "1.0",
                true, "weekly_monday", "09:00", "weekly_brief", null, false, null,
                "plain", "standard", "台.独口径"
        );
        assertThat(RadarService.toResponse(legacyBlocked).reportScheduleCustomStyleNote())
                .isEqualTo("该自定义写作风格涉及受限内容，已依规遮蔽");
    }
}
