package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.AdminPlanOrderPageResponse;
import com.pulsehub.api.api.dto.AdminRedemptionCodeItem;
import com.pulsehub.api.api.dto.AdminRedemptionPageResponse;
import com.pulsehub.api.api.dto.AdminUserPatchRequest;
import com.pulsehub.api.api.dto.AuthMeResponse;
import com.pulsehub.api.api.dto.CreateRedemptionBatchRequest;
import com.pulsehub.api.api.dto.GeneratedRedemptionCodeItemDto;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RedeemPlanCodeResponse;
import com.pulsehub.api.api.dto.RedemptionBatchResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.PlanOrderDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.RedemptionCodeDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.AiRpcClient;
import com.pulsehub.api.messaging.OpsCommandPublisher;
import com.pulsehub.api.notification.ExternalNotificationDispatcher;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.PlanOrderRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.RedemptionCodeRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthOtpService;
import com.pulsehub.api.security.AuthSessionService;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.security.LoginLockoutService;
import com.pulsehub.api.security.PasswordHasher;
import com.pulsehub.api.security.TurnstileVerifier;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.StringRedisTemplate;

class BillingRedemptionServiceTest {

    private MongoTemplate mongoTemplate;
    private UserRepository userRepository;
    private RedemptionCodeRepository redemptionCodeRepository;
    private PlanOrderRepository planOrderRepository;
    private EffectivePlanService effectivePlanService;
    private JwtTokenProvider jwtTokenProvider;
    private SlidingWindowRateLimiter rateLimiter;
    private AdminAuditLogService auditLogService;
    private BillingRedemptionService service;
    private PulseHubProperties properties;

    private final AuthenticatedUser userPrincipal =
            new AuthenticatedUser("usr_1", "alice@example.com", "user", "beta_free", 2L);
    private final AuthenticatedUser adminPrincipal =
            new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro", 1L);
    private final AdminGovernanceService.AdminActor adminActor =
            new AdminGovernanceService.AdminActor(adminPrincipal, "127.0.0.1", "tr_rcd_1");

    @BeforeEach
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        userRepository = mock(UserRepository.class);
        redemptionCodeRepository = mock(RedemptionCodeRepository.class);
        planOrderRepository = mock(PlanOrderRepository.class);
        effectivePlanService = mock(EffectivePlanService.class);
        rateLimiter = mock(SlidingWindowRateLimiter.class);

        properties = new PulseHubProperties(
                "0.10.0", "dev", "nosql", "http://127.0.0.1:8080", "http://127.0.0.1:5173",
                List.of("http://127.0.0.1:5173"),
                new PulseHubProperties.SecurityProperties(
                        "test-jwt-secret-key-must-be-at-least-32-bytes-long", 86400L, null, null, null),
                new PulseHubProperties.QuotasProperties(null, null),
                new PulseHubProperties.WebhookProperties(false),
                new PulseHubProperties.SmtpProperties("", 465, "", "", "noreply@pulsehub.local")
        );
        jwtTokenProvider = new JwtTokenProvider(properties, new ObjectMapper());
        auditLogService = new AdminAuditLogService(mongoTemplate);

        when(effectivePlanService.resolveFromUser(any(UserDocument.class), any(Instant.class)))
                .thenAnswer(inv -> {
                    UserDocument u = inv.getArgument(0);
                    Instant now = inv.getArgument(1);
                    EffectivePlanService.EffectivePlan plan =
                            EffectivePlanService.EffectivePlan.of(u.planTier(), u.planExpiresAt());
                    return plan.isExpiredAt(now) ? EffectivePlanService.EffectivePlan.free() : plan;
                });
        when(effectivePlanService.resolveFromUser(any(UserDocument.class)))
                .thenAnswer(inv -> {
                    UserDocument u = inv.getArgument(0);
                    EffectivePlanService.EffectivePlan plan =
                            EffectivePlanService.EffectivePlan.of(u.planTier(), u.planExpiresAt());
                    return plan.isExpiredAt(Instant.now()) ? EffectivePlanService.EffectivePlan.free() : plan;
                });

        service = new BillingRedemptionService(
                mongoTemplate,
                userRepository,
                redemptionCodeRepository,
                planOrderRepository,
                effectivePlanService,
                jwtTokenProvider,
                rateLimiter,
                properties,
                auditLogService
        );
    }

    @Test
    void calculatesReferencePricingCorrectly() {
        assertThat(BillingRedemptionService.calculateReferencePriceCny(30)).isEqualTo(29.0);
        assertThat(BillingRedemptionService.calculateReferencePriceCny(90)).isEqualTo(79.0);
        assertThat(BillingRedemptionService.calculateReferencePriceCny(365)).isEqualTo(269.0);
        assertThat(BillingRedemptionService.calculateReferencePriceCny(15)).isEqualTo(14.5);
        assertThat(BillingRedemptionService.calculateReferencePriceCny(7)).isEqualTo(6.77);
    }

    @Test
    void createBatchStoresSha256HashOnlyAndReturnsPlaintextOnceWithCleanAuditLog() {
        when(redemptionCodeRepository.save(any(RedemptionCodeDocument.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        RedemptionBatchResponse batch = service.createBatch(
                new CreateRedemptionBatchRequest(3, "pro", 90, 30, "XX研究团队"),
                adminActor
        );

        assertThat(batch.batchId()).startsWith("bat_");
        assertThat(batch.count()).isEqualTo(3);
        assertThat(batch.durationDays()).isEqualTo(90);
        assertThat(batch.referencePriceCnyEach()).isEqualTo(79.0);
        assertThat(batch.codes()).hasSize(3);

        ArgumentCaptor<RedemptionCodeDocument> savedCaptor = ArgumentCaptor.forClass(RedemptionCodeDocument.class);
        verify(redemptionCodeRepository, times(3)).save(savedCaptor.capture());
        List<RedemptionCodeDocument> storedDocs = savedCaptor.getAllValues();

        for (int i = 0; i < 3; i++) {
            GeneratedRedemptionCodeItemDto generated = batch.codes().get(i);
            RedemptionCodeDocument stored = storedDocs.get(i);
            assertThat(generated.code()).matches("^PH-PRO-[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}$");
            assertThat(generated.codeMasked()).startsWith("PH-PRO-****-");
            assertThat(stored.codeHash())
                    .isEqualTo(BillingRedemptionService.sha256Hex(
                            BillingRedemptionService.normalizeCodeInput(generated.code())));
            assertThat(stored.codeHash()).doesNotContain(generated.code());
            assertThat(stored.codeMasked()).isEqualTo(generated.codeMasked());
            assertThat(stored.status()).isEqualTo("active");
            assertThat(stored.durationDays()).isEqualTo(90);
        }

        ArgumentCaptor<Document> auditCaptor = ArgumentCaptor.forClass(Document.class);
        verify(mongoTemplate).insert(auditCaptor.capture(), eq("admin_audit_logs"));
        Document auditDoc = auditCaptor.getValue();
        assertThat(auditDoc.getString("action")).isEqualTo("redemption.batch_create");
        assertThat(auditDoc.getString("target_type")).isEqualTo("redemption_batch");
        assertThat(auditDoc.getString("target_id")).isEqualTo(batch.batchId());
        for (GeneratedRedemptionCodeItemDto generated : batch.codes()) {
            assertThat(auditDoc.toJson()).doesNotContain(generated.code());
        }
    }

    @Test
    void redeemUpgradesFreeUserAtomicallyAndReturnsFreshProJwt() {
        UserDocument freeUser = sampleUser("usr_1", "alice@example.com", "beta_free", null);
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(freeUser));
        when(userRepository.save(any(UserDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        when(planOrderRepository.save(any(PlanOrderDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        RedemptionCodeDocument claimed = sampleCode("rcd_1", "bat_1", "PH-PRO-ABCD-EFGH-JKLM", 30, "active", null);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RedemptionCodeDocument.class)))
                .thenReturn(claimed);

        Instant before = Instant.now();
        RedeemPlanCodeResponse res = service.redeem(userPrincipal, "  ph pro abcd efgh jklm ");
        Instant after = Instant.now();

        verify(rateLimiter).checkAllowed(RateLimitPolicies.BILLING_REDEEM, "usr_1");
        assertThat(res.planTier()).isEqualTo("pro");
        assertThat(res.planExpiresAt()).isBetween(
                before.plus(Duration.ofDays(30)).minusSeconds(2),
                after.plus(Duration.ofDays(30)).plusSeconds(2)
        );
        assertThat(res.order().source()).isEqualTo("redemption_code");
        assertThat(res.order().referencePriceCny()).isEqualTo(29.0);
        assertThat(res.order().fromPlanTier()).isEqualTo("beta_free");
        assertThat(res.order().toPlanTier()).isEqualTo("pro");
        assertThat(res.order().codeMasked()).isEqualTo("PH-PRO-****-JKLM");
        verify(effectivePlanService).evict("usr_1");

        AuthenticatedUser verified = jwtTokenProvider.verifyToken(res.accessToken());
        assertThat(verified.planTier()).isEqualTo("pro");
        assertThat(verified.tokenVersion()).isEqualTo(freeUser.effectiveTokenVersion());
    }

    @Test
    void redeemStacksDurationOnActiveTemporaryPro() {
        Instant existingExpiry = Instant.now().plus(Duration.ofDays(12));
        UserDocument tempPro = sampleUser("usr_1", "alice@example.com", "pro", existingExpiry);
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(tempPro));
        when(userRepository.save(any(UserDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        when(planOrderRepository.save(any(PlanOrderDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        RedemptionCodeDocument claimed = sampleCode("rcd_2", "bat_1", "PH-PRO-2345-6789-ABCD", 90, "active", null);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RedemptionCodeDocument.class)))
                .thenReturn(claimed);

        RedeemPlanCodeResponse res = service.redeem(userPrincipal, "PH-PRO-2345-6789-ABCD");
        assertThat(res.planExpiresAt()).isEqualTo(existingExpiry.plus(Duration.ofDays(90)));
        assertThat(res.order().fromPlanTier()).isEqualTo("pro");
        assertThat(res.order().effectiveFrom()).isEqualTo(existingExpiry);
        assertThat(res.order().effectiveUntil()).isEqualTo(existingExpiry.plus(Duration.ofDays(90)));
        assertThat(res.order().referencePriceCny()).isEqualTo(79.0);
    }

    @Test
    void redeemRejectsPermanentProWithoutConsumingCode() {
        UserDocument permPro = sampleUser("usr_1", "alice@example.com", "pro", null);
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(permPro));

        assertThatThrownBy(() -> service.redeem(userPrincipal, "PH-PRO-2345-6789-ABCD"))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    PulseHubException phe = (PulseHubException) ex;
                    assertThat(phe.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                    assertThat(phe.getMessage()).contains("永久专业版");
                });

        verify(mongoTemplate, never()).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RedemptionCodeDocument.class));
        verify(planOrderRepository, never()).save(any());
    }

    @Test
    void redeemRejectsUnknownRedeemedRevokedAndExpiredCodesWithoutLeakingEmails() {
        UserDocument freeUser = sampleUser("usr_1", "alice@example.com", "beta_free", null);
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(freeUser));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RedemptionCodeDocument.class)))
                .thenReturn(null);

        String code = "PH-PRO-AAAA-BBBB-CCCC";
        String hash = BillingRedemptionService.sha256Hex(BillingRedemptionService.normalizeCodeInput(code));

        // Unknown
        when(redemptionCodeRepository.findByCodeHash(hash)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.redeem(userPrincipal, code))
                .isInstanceOf(PulseHubException.class)
                .hasMessageContaining("无效或不存在");

        // Already redeemed (double-spend) - must NOT leak redeemed_by_email
        RedemptionCodeDocument redeemedDoc = new RedemptionCodeDocument(
                "id", "rcd_x", "bat_1", hash, "PH-PRO-****-CCCC", "pro", 30, null,
                "redeemed", null, "usr_other", "secret-other@example.com", Instant.now(),
                null, null, null, "admin", Instant.now(), "1.0"
        );
        when(redemptionCodeRepository.findByCodeHash(hash)).thenReturn(Optional.of(redeemedDoc));
        assertThatThrownBy(() -> service.redeem(userPrincipal, code))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    assertThat(ex.getMessage()).contains("已被使用");
                    assertThat(ex.getMessage()).doesNotContain("secret-other@example.com");
                });

        // Revoked
        RedemptionCodeDocument revokedDoc = sampleCode("rcd_rev", "bat_1", code, 30, "revoked", null);
        when(redemptionCodeRepository.findByCodeHash(hash)).thenReturn(Optional.of(revokedDoc));
        assertThatThrownBy(() -> service.redeem(userPrincipal, code))
                .isInstanceOf(PulseHubException.class)
                .hasMessageContaining("已作废");

        // Expired
        RedemptionCodeDocument expiredDoc = sampleCode("rcd_exp", "bat_1", code, 30, "active",
                Instant.now().minusSeconds(60));
        when(redemptionCodeRepository.findByCodeHash(hash)).thenReturn(Optional.of(expiredDoc));
        assertThatThrownBy(() -> service.redeem(userPrincipal, code))
                .isInstanceOf(PulseHubException.class)
                .hasMessageContaining("已过期");
    }

    @Test
    void revokeCodeAuditsAndRejectsMissingOrRedeemed() {
        RedemptionCodeDocument revoked = sampleCode("rcd_1", "bat_1", "PH-PRO-AAAA-BBBB-CCCC", 30, "revoked", null);
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RedemptionCodeDocument.class)))
                .thenReturn(revoked);

        AdminRedemptionCodeItem item = service.revokeCode("rcd_1", "客户取消", adminActor);
        assertThat(item.status()).isEqualTo("revoked");

        ArgumentCaptor<Document> auditCaptor = ArgumentCaptor.forClass(Document.class);
        verify(mongoTemplate).insert(auditCaptor.capture(), eq("admin_audit_logs"));
        assertThat(auditCaptor.getValue().getString("action")).isEqualTo("redemption.revoke");
        assertThat(auditCaptor.getValue().getString("target_type")).isEqualTo("redemption_code");

        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(RedemptionCodeDocument.class)))
                .thenReturn(null);
        when(redemptionCodeRepository.findByCodeId("rcd_missing")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.revokeCode("rcd_missing", "oops", adminActor))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);

        when(redemptionCodeRepository.findByCodeId("rcd_used"))
                .thenReturn(Optional.of(sampleCode("rcd_used", "bat_1", "PH-PRO-2345-6789-WXYZ", 30, "redeemed", null)));
        assertThatThrownBy(() -> service.revokeCode("rcd_used", "late", adminActor))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void auditLogStripsRedemptionPlaintextKeys() {
        var entry = auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                adminPrincipal, "127.0.0.1", "redemption.batch_create", "redemption_batch", "bat_1", "note",
                Map.of("redemption_code", "PH-PRO-SECRET-1", "raw_code", "SECRET-2", "code_plaintext", "SECRET-3", "count", 2),
                Map.of("code_plaintext", "SECRET-4", "target_plan_tier", "pro")
        ));
        assertThat(entry.before()).containsOnlyKeys("count");
        assertThat(entry.after()).containsOnlyKeys("target_plan_tier");
    }

    @Test
    void listAdminRedemptionsAndPlanOrdersReturnSummaryStats() {
        RedemptionCodeDocument codeDoc = sampleCode("rcd_1", "bat_1", "PH-PRO-2345-6789-WXYZ", 30, "active", null);
        when(mongoTemplate.count(any(Query.class), eq(RedemptionCodeDocument.COLLECTION))).thenReturn(1L);
        when(mongoTemplate.find(any(Query.class), eq(RedemptionCodeDocument.class), eq(RedemptionCodeDocument.COLLECTION)))
                .thenReturn(List.of(codeDoc));

        AdminRedemptionPageResponse redemptions = service.listAdminRedemptions(
                new BillingRedemptionService.AdminRedemptionQuery("active", null, null, 0, 100));
        assertThat(redemptions.page()).isEqualTo(1);
        assertThat(redemptions.size()).isEqualTo(50);
        assertThat(redemptions.items()).hasSize(1);
        assertThat(redemptions.summary().active()).isEqualTo(1L);

        PlanOrderDocument orderDoc = new PlanOrderDocument(
                "oid", "ord_1", "usr_1", "alice@example.com", "usr_1", "redemption_code",
                "rcd_1", "bat_1", "PH-PRO-****-WXYZ", "beta_free", "pro", 30,
                Instant.now(), Instant.now().plus(Duration.ofDays(30)), 29.0, "completed", Instant.now(), "1.0"
        );
        when(mongoTemplate.count(any(Query.class), eq(PlanOrderDocument.COLLECTION))).thenReturn(2L);
        when(mongoTemplate.count(any(Query.class), eq("users"))).thenReturn(5L);
        when(mongoTemplate.find(any(Query.class), eq(PlanOrderDocument.class), eq(PlanOrderDocument.COLLECTION)))
                .thenReturn(List.of(orderDoc));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq(PlanOrderDocument.COLLECTION)))
                .thenReturn(List.of(
                        new Document("reference_price_cny", 29.0),
                        new Document("reference_price_cny", 79.0)
                ));

        AdminPlanOrderPageResponse orders = service.listAdminPlanOrders(
                new BillingRedemptionService.AdminPlanOrderQuery("redemption_code", "alice", 1, 20));
        assertThat(orders.items()).hasSize(1);
        assertThat(orders.summary().totalReferenceRevenueCny()).isEqualTo(108.0);
        assertThat(orders.summary().activeProUsers()).isEqualTo(5L);
    }

    @Test
    void adminGovernanceManualPlanChangeEvictsCacheAndWritesAdminGrantOrder() {
        UserDocument tempPro = sampleUser("usr_1", "alice@example.com", "pro", Instant.now().plus(Duration.ofDays(15)));
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(tempPro));
        when(userRepository.save(any(UserDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        when(planOrderRepository.save(any(PlanOrderDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        AdminGovernanceService governance = new AdminGovernanceService(
                mongoTemplate,
                userRepository,
                mock(RadarRuleRepository.class),
                mock(AuthSessionService.class),
                mock(StringRedisTemplate.class),
                mock(OpsCommandPublisher.class),
                auditLogService,
                effectivePlanService,
                planOrderRepository
        );

        governance.updateUser("usr_1", new AdminUserPatchRequest(null, null, "beta_free", "manual reset"), adminActor);

        verify(effectivePlanService).evict("usr_1");
        ArgumentCaptor<PlanOrderDocument> orderCaptor = ArgumentCaptor.forClass(PlanOrderDocument.class);
        verify(planOrderRepository).save(orderCaptor.capture());
        PlanOrderDocument grant = orderCaptor.getValue();
        assertThat(grant.source()).isEqualTo("admin_grant");
        assertThat(grant.fromPlanTier()).isEqualTo("pro");
        assertThat(grant.toPlanTier()).isEqualTo("beta_free");
        assertThat(grant.effectiveUntil()).isNull();
        assertThat(grant.referencePriceCny()).isEqualTo(0.0);

        ArgumentCaptor<UserDocument> userCaptor = ArgumentCaptor.forClass(UserDocument.class);
        verify(userRepository).save(userCaptor.capture());
        assertThat(userCaptor.getValue().planExpiresAt()).isNull();
    }

    @Test
    void authServiceGetCurrentUserReflectsEffectivePlanAndExpiry() {
        Instant expired = Instant.now().minusSeconds(300);
        UserDocument expiredPro = sampleUser("usr_1", "alice@example.com", "pro", expired);
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(expiredPro));
        QuotaService quotaService = mock(QuotaService.class);
        when(quotaService.getTodayQuotas("usr_1", "beta_free")).thenReturn(List.of());
        when(quotaService.getRadarLimit("beta_free")).thenReturn(10);

        AuthService authService = new AuthService(
                userRepository,
                mock(NotificationChannelRepository.class),
                mock(RadarRuleRepository.class),
                mock(DeliveryLogRepository.class),
                mock(PasswordHasher.class),
                jwtTokenProvider,
                quotaService,
                rateLimiter,
                properties,
                mock(AuthOtpService.class),
                mock(AuthSessionService.class),
                mock(LoginLockoutService.class),
                mock(TurnstileVerifier.class),
                mock(MailSender.class),
                null,
                effectivePlanService
        );

        AuthenticatedUser staleJwtPrincipal = new AuthenticatedUser("usr_1", "alice@example.com", "user", "pro", 1L);
        AuthMeResponse me = authService.getCurrentUser(staleJwtPrincipal);
        assertThat(me.user().planTier()).isEqualTo("beta_free");
        assertThat(me.user().planExpiresAt()).isNull();
        assertThat(me.radarLimit()).isEqualTo(10);
    }

    @Test
    void radarDigestServiceUsesEffectivePlanForBothManualAndScheduledDigests() {
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        QuotaService quotaService = mock(QuotaService.class);
        AiRpcClient aiRpcClient = mock(AiRpcClient.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);

        Instant now = Instant.now();
        RadarRuleDocument radar = new RadarRuleDocument(
                "rid", "rad_1", "usr_1", "usr_1", "AI 动态",
                List.of("AI"), List.of(), "AI 监管", List.of(), null,
                0.62, true, null, null, now, null, false, "08:00", null,
                List.of(), RadarRuleDocument.SYNC_STATUS_SYNCED, now, now, now, "1.0"
        );
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(radar));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("delivery_logs")))
                .thenReturn(List.of(new Document("event_id", "evt_1")));
        EventDocument passedEvent = new EventDocument(
                "eid", "evt_1", "evt_1", "ai_tech", "AI 新进展", "导语", null,
                List.of(), List.of(), List.of(), List.of(), List.of("信源"),
                1, 1, "passed", true, 50.0, now, now, "1.0"
        );
        when(eventRepo.findByEventIdInAndSafetyStatus(any(), eq("passed")))
                .thenReturn(List.of(passedEvent));
        when(aiRpcClient.requestRadarDigest(any())).thenReturn(new RadarDigestResponse(
                "dig_1", "摘要", List.of(), List.of(), 1, List.of("evt_1"), false, now
        ));
        when(effectivePlanService.resolvePlanTier("usr_1", "pro")).thenReturn("beta_free");

        UserDocument expiredPro = sampleUser("usr_1", "alice@example.com", "pro", now.minusSeconds(60));
        when(userRepository.findByUserId("usr_1")).thenReturn(Optional.of(expiredPro));
        when(channelRepo.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1")).thenReturn(List.of());

        RadarDigestService digestService = new RadarDigestService(
                radarRepo,
                mock(DeliveryLogRepository.class),
                eventRepo,
                channelRepo,
                userRepository,
                mongoTemplate,
                quotaService,
                rateLimiter,
                aiRpcClient,
                mock(ExternalNotificationDispatcher.class),
                properties,
                null,
                effectivePlanService
        );

        AuthenticatedUser staleProJwt = new AuthenticatedUser("usr_1", "alice@example.com", "user", "pro", 2L);
        digestService.generateDigest(staleProJwt, "rad_1", true);
        verify(effectivePlanService).resolvePlanTier("usr_1", "pro");
        verify(quotaService).consume("usr_1", "beta_free", QuotaMetric.RADAR_DIGESTS);

        digestService.deliverDigestToChannels(radar, true);
        verify(effectivePlanService).resolveFromUser(expiredPro);
        verify(quotaService, times(2)).consume("usr_1", "beta_free", QuotaMetric.RADAR_DIGESTS);
    }

    @Test
    void redemptionCodeEffectiveStatusTreatsExactExpiryTimestampAsExpired() {
        Instant boundary = Instant.parse("2026-12-23T12:00:00Z");
        RedemptionCodeDocument doc = sampleCode("rcd_eq", "bat_1", "PH-PRO-2345-6789-WXYZ", 30, "active", boundary);
        assertThat(doc.effectiveStatus(boundary)).isEqualTo("expired");
        assertThat(doc.effectiveStatus(boundary.minusSeconds(1))).isEqualTo("active");
    }

    private static UserDocument sampleUser(String userId, String email, String planTier, Instant expiresAt) {
        Instant now = Instant.parse("2026-12-23T08:00:00Z");
        return new UserDocument(
                "mongo_" + userId, userId, userId, email, "Alice", "hash",
                "user", planTier, List.of(), "rss_" + userId, "active",
                now, now, "1.0", Boolean.TRUE, 2L, now, expiresAt
        );
    }

    private static RedemptionCodeDocument sampleCode(
            String codeId,
            String batchId,
            String rawCode,
            int durationDays,
            String status,
            Instant expiresAt
    ) {
        Instant now = Instant.parse("2026-12-23T08:00:00Z");
        return new RedemptionCodeDocument(
                "mongo_" + codeId,
                codeId,
                batchId,
                BillingRedemptionService.sha256Hex(BillingRedemptionService.normalizeCodeInput(rawCode)),
                BillingRedemptionService.maskCode(rawCode),
                "pro",
                durationDays,
                "测试席位",
                status,
                expiresAt,
                null, null, null, null, null, null,
                "admin@pulsehub.local",
                now,
                "1.0"
        );
    }
}
