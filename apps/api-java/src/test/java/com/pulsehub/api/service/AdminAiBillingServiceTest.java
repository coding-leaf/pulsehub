package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.AdminAiBillingResponse;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigPayload;
import com.pulsehub.api.api.dto.AdminAiBudgetConfigUpdateRequest;
import com.pulsehub.api.api.dto.AdminAiDailyBillingItemDto;
import com.pulsehub.api.api.dto.AdminAiEmergencyStopRequest;
import com.pulsehub.api.api.dto.AdminAiOperationBreakdownDto;
import com.pulsehub.api.api.dto.AdminAiUnitEconomicsDto;
import com.pulsehub.api.api.dto.AdminAiUnitEconomicsDto.OperationUnitCostDto;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

class AdminAiBillingServiceTest {

    private MongoTemplate mongoTemplate;
    private AdminAiBillingService service;

    @BeforeEach
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        service = new AdminAiBillingService(mongoTemplate);
    }

    @Test
    void returnsDefaultConfigWhenGlobalDocumentIsAbsent() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_config")))
                .thenReturn(null);

        AdminAiBudgetConfigPayload config = service.getConfig();

        assertThat(config.dailyBudgetUsd()).isEqualTo(5.0);
        assertThat(config.dailyTokenLimit()).isEqualTo(2_000_000L);
        assertThat(config.promptUsdPer1m()).isEqualTo(0.27);
        assertThat(config.completionUsdPer1m()).isEqualTo(1.10);
        assertThat(config.usdToCnyRate()).isEqualTo(7.20);
        assertThat(config.emergencyStop()).isFalse();
        assertThat(config.emergencyStopReason()).isNull();
    }

    @Test
    void getBillingZeroFills7dAnd30dAndHandlesLegacyAndBreakdownDocs() {
        LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);
        String todayStr = todayUtc.toString();
        String yesterdayStr = todayUtc.minusDays(1).toString();
        String threeDaysAgoStr = todayUtc.minusDays(3).toString();

        Document configDoc = new Document("_id", "global")
                .append("daily_budget_usd", 8.0)
                .append("daily_token_limit", 4_000_000L)
                .append("prompt_usd_per_1m", 0.27)
                .append("completion_usd_per_1m", 1.10)
                .append("usd_to_cny_rate", 7.25)
                .append("emergency_stop", true)
                .append("emergency_stop_reason", "cost spike check");
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_config")))
                .thenReturn(configDoc);

        // Legacy doc without breakdown field
        Document legacyDoc = new Document("day", threeDaysAgoStr)
                .append("call_count", 3L)
                .append("prompt_tokens", 600L)
                .append("completion_tokens", 400L)
                .append("total_tokens", 1000L)
                .append("total_cost_usd", 0.01)
                .append("budget_limit_usd", 5.0)
                .append("token_limit", 2_000_000L)
                .append("circuit_open", true)
                .append("blocked_count", 2L);

        // Modern doc with breakdown + unknown operation normalized to other
        Document todayBreakdown = new Document()
                .append("stage1_screen", new Document("calls", 2L)
                        .append("prompt_tokens", 1000L)
                        .append("completion_tokens", 500L)
                        .append("total_tokens", 1500L)
                        .append("cost_usd", 0.002))
                .append("stage2_summary", new Document("calls", 1L)
                        .append("prompt_tokens", 2000L)
                        .append("completion_tokens", 500L)
                        .append("total_tokens", 2500L)
                        .append("cost_usd", 0.004))
                .append("experimental_op", new Document("calls", 1L)
                        .append("prompt_tokens", 500L)
                        .append("completion_tokens", 500L)
                        .append("total_tokens", 1000L)
                        .append("cost_usd", 0.001));
        Document todayDoc = new Document("day", todayStr)
                .append("call_count", 4L)
                .append("prompt_tokens", 3500L)
                .append("completion_tokens", 1500L)
                .append("total_tokens", 5000L)
                .append("total_cost_usd", 0.007)
                .append("budget_limit_usd", 5.0)
                .append("token_limit", 2_000_000L)
                .append("circuit_open", false)
                .append("blocked_count", 1L)
                .append("breakdown", todayBreakdown);

        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("ai_budget_daily")))
                .thenReturn(List.of(legacyDoc, todayDoc));

        AdminAiBillingResponse billing7d = service.getBilling(7);
        assertThat(billing7d.periodDays()).isEqualTo(7);
        assertThat(billing7d.daily()).hasSize(7);
        assertThat(billing7d.daily().get(0).day()).isEqualTo(todayUtc.minusDays(6).toString());
        assertThat(billing7d.daily().get(6).day()).isEqualTo(todayStr);

        // Historical missing day (yesterday) should be zero-filled and NOT effectiveBlocked even with emergency_stop
        AdminAiDailyBillingItemDto yesterdayItem = billing7d.daily().stream()
                .filter(d -> d.day().equals(yesterdayStr))
                .findFirst()
                .orElseThrow();
        assertThat(yesterdayItem.callCount()).isZero();
        assertThat(yesterdayItem.totalTokens()).isZero();
        assertThat(yesterdayItem.effectiveBlocked()).isFalse();
        assertThat(yesterdayItem.breakdown())
                .extracting(AdminAiOperationBreakdownDto::operation)
                .containsExactly("stage1_screen", "stage2_summary", "ai_qa", "radar_digest", "intel_report");
        assertThat(yesterdayItem.breakdown()).allSatisfy(b -> assertThat(b.sharePct()).isZero());

        // Legacy day without breakdown should still have 5 canonical zero rows and circuitOpen == effectiveBlocked
        AdminAiDailyBillingItemDto legacyItem = billing7d.daily().stream()
                .filter(d -> d.day().equals(threeDaysAgoStr))
                .findFirst()
                .orElseThrow();
        assertThat(legacyItem.circuitOpen()).isTrue();
        assertThat(legacyItem.effectiveBlocked()).isTrue();
        assertThat(legacyItem.totalCostCny()).isEqualTo(0.0725);
        assertThat(legacyItem.breakdown())
                .extracting(AdminAiOperationBreakdownDto::operation)
                .containsExactly("stage1_screen", "stage2_summary", "ai_qa", "radar_digest", "intel_report");

        // Today should have effectiveBlocked = true due to emergency_stop, prefer global config limits, and include 'other'
        assertThat(billing7d.today().budgetLimitUsd()).isEqualTo(8.0);
        assertThat(billing7d.today().tokenLimit()).isEqualTo(4_000_000L);
        assertThat(billing7d.today().circuitOpen()).isFalse();
        assertThat(billing7d.today().effectiveBlocked()).isTrue();
        assertThat(billing7d.today().breakdown())
                .extracting(AdminAiOperationBreakdownDto::operation)
                .containsExactly("stage1_screen", "stage2_summary", "ai_qa", "radar_digest", "intel_report", "other");
        assertThat(billing7d.today().breakdown().get(0).sharePct()).isEqualTo(30.0);
        assertThat(billing7d.today().breakdown().get(1).sharePct()).isEqualTo(50.0);
        assertThat(billing7d.today().breakdown().get(5).sharePct()).isEqualTo(20.0);

        // Period summary aggregates across all 7 days
        assertThat(billing7d.periodSummary().callCount()).isEqualTo(7L);
        assertThat(billing7d.periodSummary().totalTokens()).isEqualTo(6000L);
        assertThat(billing7d.periodSummary().totalCostUsd()).isEqualTo(0.017);
        assertThat(billing7d.periodSummary().totalCostCny()).isEqualTo(0.1233);
        assertThat(billing7d.periodSummary().blockedCount()).isEqualTo(3L);

        // 30d zero-fill check
        AdminAiBillingResponse billing30d = service.getBilling(30);
        assertThat(billing30d.periodDays()).isEqualTo(30);
        assertThat(billing30d.daily()).hasSize(30);
        assertThat(billing30d.daily().get(0).day()).isEqualTo(todayUtc.minusDays(29).toString());
        assertThat(billing30d.daily().get(29).day()).isEqualTo(todayStr);
    }

    @Test
    void getBillingRejectsOutOfRangeDays() {
        assertThatThrownBy(() -> service.getBilling(0))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        assertThatThrownBy(() -> service.getBilling(91))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
    }

    @Test
    void updateConfigValidatesRangesAndFiniteValues() {
        AuthenticatedUser admin = new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro");

        List<AdminAiBudgetConfigUpdateRequest> invalidRequests = List.of(
                new AdminAiBudgetConfigUpdateRequest(0.0, 2_000_000L, 0.27, 1.10, 7.2),
                new AdminAiBudgetConfigUpdateRequest(10001.0, 2_000_000L, 0.27, 1.10, 7.2),
                new AdminAiBudgetConfigUpdateRequest(Double.NaN, 2_000_000L, 0.27, 1.10, 7.2),
                new AdminAiBudgetConfigUpdateRequest(5.0, 999L, 0.27, 1.10, 7.2),
                new AdminAiBudgetConfigUpdateRequest(5.0, 1_000_000_001L, 0.27, 1.10, 7.2),
                new AdminAiBudgetConfigUpdateRequest(5.0, 2_000_000L, -0.1, 1.10, 7.2),
                new AdminAiBudgetConfigUpdateRequest(5.0, 2_000_000L, 0.27, 1001.0, 7.2),
                new AdminAiBudgetConfigUpdateRequest(5.0, 2_000_000L, 0.27, 1.10, 0.5),
                new AdminAiBudgetConfigUpdateRequest(5.0, 2_000_000L, 0.27, 1.10, 51.0)
        );

        for (AdminAiBudgetConfigUpdateRequest req : invalidRequests) {
            assertThatThrownBy(() -> service.updateConfig(admin, req))
                    .isInstanceOf(PulseHubException.class)
                    .satisfies(ex -> assertThat(((PulseHubException) ex).getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        }
        verify(mongoTemplate, never()).findAndModify(any(), any(), any(), eq(Document.class), any());
    }

    @Test
    void updateConfigUpsertsGlobalConfigWithoutClearingEmergencyStopAndClearsAutoCircuitWhenCapsRaised() {
        AuthenticatedUser admin = new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro");
        String todayStr = LocalDate.now(ZoneOffset.UTC).toString();

        Document updatedConfigDoc = new Document("_id", "global")
                .append("daily_budget_usd", 20.0)
                .append("daily_token_limit", 5_000_000L)
                .append("prompt_usd_per_1m", 0.30)
                .append("completion_usd_per_1m", 1.20)
                .append("usd_to_cny_rate", 7.30)
                .append("emergency_stop", true)
                .append("emergency_stop_reason", "manual freeze")
                .append("updated_by", "admin@pulsehub.local")
                .append("updated_at", Instant.now());
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(Document.class), eq("ai_budget_config"))).thenReturn(updatedConfigDoc);

        Document existingToday = new Document("day", todayStr)
                .append("total_cost_usd", 6.5)
                .append("total_tokens", 2_200_000L)
                .append("circuit_open", true);
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_daily")))
                .thenReturn(existingToday);

        AdminAiBudgetConfigPayload result = service.updateConfig(
                admin,
                new AdminAiBudgetConfigUpdateRequest(20.0, 5_000_000L, 0.30, 1.20, 7.30)
        );

        assertThat(result.dailyBudgetUsd()).isEqualTo(20.0);
        assertThat(result.dailyTokenLimit()).isEqualTo(5_000_000L);
        assertThat(result.emergencyStop()).isTrue();
        assertThat(result.emergencyStopReason()).isEqualTo("manual freeze");

        ArgumentCaptor<Update> configUpdateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).findAndModify(any(Query.class), configUpdateCaptor.capture(),
                any(FindAndModifyOptions.class), eq(Document.class), eq("ai_budget_config"));
        Document setDoc = configUpdateCaptor.getValue().getUpdateObject().get("$set", Document.class);
        assertThat(setDoc.containsKey("emergency_stop")).isFalse();

        ArgumentCaptor<Update> dailyUpdateCaptor = ArgumentCaptor.forClass(Update.class);
        verify(mongoTemplate).updateFirst(any(Query.class), dailyUpdateCaptor.capture(), eq("ai_budget_daily"));
        Document dailySet = dailyUpdateCaptor.getValue().getUpdateObject().get("$set", Document.class);
        assertThat(dailySet.getDouble("budget_limit_usd")).isEqualTo(20.0);
        assertThat(dailySet.getLong("token_limit")).isEqualTo(5_000_000L);
        assertThat(dailySet.getBoolean("circuit_open")).isFalse();
    }

    @Test
    void setEmergencyStopNormalizesReasonAndUpsertsWithDefaults() {
        AuthenticatedUser admin = new AuthenticatedUser("usr_admin", "admin@pulsehub.local", "admin", "pro");
        String longReason = "  " + "x".repeat(150) + "  ";

        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class),
                eq(Document.class), eq("ai_budget_config"))).thenAnswer(inv -> {
                    Update update = inv.getArgument(1);
                    Document setDoc = update.getUpdateObject().get("$set", Document.class);
                    Document setOnInsert = update.getUpdateObject().get("$setOnInsert", Document.class);
                    Document merged = new Document("_id", "global");
                    if (setOnInsert != null) {
                        merged.putAll(setOnInsert);
                    }
                    if (setDoc != null) {
                        merged.putAll(setDoc);
                    }
                    return merged;
                });

        AdminAiBudgetConfigPayload enabled = service.setEmergencyStop(
                admin,
                new AdminAiEmergencyStopRequest(true, longReason)
        );
        assertThat(enabled.emergencyStop()).isTrue();
        assertThat(enabled.emergencyStopReason()).hasSize(120);
        assertThat(enabled.dailyBudgetUsd()).isEqualTo(5.0);
        assertThat(enabled.dailyTokenLimit()).isEqualTo(2_000_000L);
        assertThat(enabled.updatedBy()).isEqualTo("admin@pulsehub.local");

        AdminAiBudgetConfigPayload disabled = service.setEmergencyStop(
                admin,
                new AdminAiEmergencyStopRequest(false, "should be cleared")
        );
        assertThat(disabled.emergencyStop()).isFalse();
        assertThat(disabled.emergencyStopReason()).isNull();
    }

    @Test
    void unitEconomicsUsesTheoreticalBaselineWhenUserOpsHaveZeroCalls() {
        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_config")))
                .thenReturn(new Document("_id", "global")
                        .append("daily_budget_usd", 5.0)
                        .append("daily_token_limit", 2_000_000L)
                        .append("prompt_usd_per_1m", 0.27)
                        .append("completion_usd_per_1m", 1.10)
                        .append("usd_to_cny_rate", 7.20));
        // Only pipeline stage1_screen calls exist, no user-facing ai_qa / radar_digest / intel_report calls
        String todayStr = LocalDate.now(ZoneOffset.UTC).toString();
        Document todayDoc = new Document("day", todayStr)
                .append("call_count", 2L)
                .append("prompt_tokens", 1000L)
                .append("completion_tokens", 500L)
                .append("total_tokens", 1500L)
                .append("total_cost_usd", 0.001)
                .append("breakdown", new Document("stage1_screen",
                        new Document("calls", 2L)
                                .append("prompt_tokens", 1000L)
                                .append("completion_tokens", 500L)
                                .append("total_tokens", 1500L)
                                .append("cost_usd", 0.001)));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("ai_budget_daily")))
                .thenReturn(List.of(todayDoc));
        when(mongoTemplate.count(any(Query.class), eq("users"))).thenReturn(0L);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("plan_orders"))).thenReturn(List.of());

        AdminAiUnitEconomicsDto ue = service.getBilling(7).unitEconomics();
        assertThat(ue).isNotNull();
        assertThat(ue.periodDays()).isEqualTo(7);
        assertThat(ue.proMonthlyPriceCny()).isEqualTo(29.0);
        assertThat(ue.activeProUsers()).isZero();
        assertThat(ue.totalReferenceRevenueCny()).isZero();
        assertThat(ue.totalAiCostCny()).isEqualTo(0.0072);
        assertThat(ue.netMarginCny()).isEqualTo(-0.0072);
        assertThat(ue.costBasis()).isEqualTo("theoretical_baseline");

        assertThat(ue.operationUnitCosts())
                .extracting(OperationUnitCostDto::operation)
                .containsExactly("ai_qa", "radar_digest", "intel_report", "stage1_screen", "stage2_summary");
        OperationUnitCostDto qaUnit = ue.operationUnitCosts().get(0);
        assertThat(qaUnit.calls()).isZero();
        assertThat(qaUnit.avgTokensPerCall()).isZero();
        assertThat(qaUnit.avgCostUsdPerCall()).isZero();
        assertThat(qaUnit.avgCostCnyPerCall()).isZero();

        OperationUnitCostDto s1Unit = ue.operationUnitCosts().get(3);
        assertThat(s1Unit.calls()).isEqualTo(2L);
        assertThat(s1Unit.avgTokensPerCall()).isEqualTo(750L);
        assertThat(s1Unit.avgCostUsdPerCall()).isEqualTo(0.0005);
        assertThat(s1Unit.avgCostCnyPerCall()).isEqualTo(0.0036);

        // Theoretical baselines at (0.27 prompt / 1.10 completion USD per 1M) * 7.20 CNY/USD:
        // ai_qa: (1500*0.27 + 500*1.10)/1e6 * 7.20 = 0.006876
        // radar_digest: (2200*0.27 + 700*1.10)/1e6 * 7.20 = 0.009821
        // intel_report: (3500*0.27 + 1200*1.10)/1e6 * 7.20 = 0.016308
        assertThat(ue.proStressTest().dailyAiQaLimit()).isEqualTo(200);
        assertThat(ue.proStressTest().dailyRadarDigestLimit()).isEqualTo(100);
        assertThat(ue.proStressTest().qaUnitCostCny()).isEqualTo(0.006876);
        assertThat(ue.proStressTest().digestUnitCostCny()).isEqualTo(0.009821);
        assertThat(ue.proStressTest().reportUnitCostCny()).isEqualTo(0.016308);
        assertThat(ue.proStressTest().typicalMonthlyCostCny()).isEqualTo(1.4565);
        assertThat(ue.proStressTest().typicalGrossMarginPct()).isEqualTo(94.98);
        assertThat(ue.proStressTest().fullLoadMonthlyCostCny()).isEqualTo(70.719);
        assertThat(ue.proStressTest().fullLoadGrossMarginPct()).isEqualTo(-143.86);
    }

    @Test
    void unitEconomicsUsesObservedSamplesRevenueNetMarginAndConfiguredQuotas() {
        PulseHubProperties props = new PulseHubProperties(
                "0.1", "test", "nosql", null, null, List.of(), null,
                new PulseHubProperties.QuotasProperties(
                        null,
                        new PulseHubProperties.TierQuota(100, 5000, 1000, 500, 10000, 150, 60)
                ),
                null, null, null, null
        );
        AdminAiBillingService customService = new AdminAiBillingService(mongoTemplate, props);

        when(mongoTemplate.findOne(any(Query.class), eq(Document.class), eq("ai_budget_config")))
                .thenReturn(new Document("_id", "global")
                        .append("daily_budget_usd", 10.0)
                        .append("daily_token_limit", 4_000_000L)
                        .append("prompt_usd_per_1m", 0.27)
                        .append("completion_usd_per_1m", 1.10)
                        .append("usd_to_cny_rate", 7.25));

        String todayStr = LocalDate.now(ZoneOffset.UTC).toString();
        Document todayDoc = new Document("day", todayStr)
                .append("call_count", 16L)
                .append("prompt_tokens", 20_000L)
                .append("completion_tokens", 8_000L)
                .append("total_tokens", 28_000L)
                .append("total_cost_usd", 0.025)
                .append("breakdown", new Document()
                        .append("ai_qa", new Document("calls", 10L)
                                .append("prompt_tokens", 12_000L)
                                .append("completion_tokens", 4_000L)
                                .append("total_tokens", 16_000L)
                                .append("cost_usd", 0.008))
                        .append("radar_digest", new Document("calls", 4L)
                                .append("prompt_tokens", 5_000L)
                                .append("completion_tokens", 2_000L)
                                .append("total_tokens", 7_000L)
                                .append("cost_usd", 0.007))
                        .append("intel_report", new Document("calls", 2L)
                                .append("prompt_tokens", 3_000L)
                                .append("completion_tokens", 2_000L)
                                .append("total_tokens", 5_000L)
                                .append("cost_usd", 0.010)));
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("ai_budget_daily")))
                .thenReturn(List.of(todayDoc));
        when(mongoTemplate.count(any(Query.class), eq("users"))).thenReturn(3L);
        when(mongoTemplate.find(any(Query.class), eq(Document.class), eq("plan_orders"))).thenReturn(List.of(
                new Document("reference_price_cny", 29.0),
                new Document("reference_price_cny", 58.0)
        ));

        AdminAiUnitEconomicsDto ue = customService.getBilling(7).unitEconomics();
        assertThat(ue.costBasis()).isEqualTo("observed");
        assertThat(ue.activeProUsers()).isEqualTo(3L);
        assertThat(ue.totalReferenceRevenueCny()).isEqualTo(87.0);
        // periodCostCny = round4(0.025 * 7.25) = 0.1813
        assertThat(ue.totalAiCostCny()).isEqualTo(0.1813);
        assertThat(ue.netMarginCny()).isEqualTo(86.8187);

        // Observed avg CNY per call:
        // ai_qa: 0.008 * 7.25 / 10 = 0.0058
        // radar_digest: 0.007 * 7.25 / 4 = 0.012688
        // intel_report: 0.010 * 7.25 / 2 = 0.03625
        assertThat(ue.operationUnitCosts().get(0).avgTokensPerCall()).isEqualTo(1600L);
        assertThat(ue.operationUnitCosts().get(0).avgCostUsdPerCall()).isEqualTo(0.0008);
        assertThat(ue.operationUnitCosts().get(0).avgCostCnyPerCall()).isEqualTo(0.0058);

        assertThat(ue.proStressTest().dailyAiQaLimit()).isEqualTo(150);
        assertThat(ue.proStressTest().dailyRadarDigestLimit()).isEqualTo(60);
        assertThat(ue.proStressTest().qaUnitCostCny()).isEqualTo(0.0058);
        assertThat(ue.proStressTest().digestUnitCostCny()).isEqualTo(0.012688);
        assertThat(ue.proStressTest().reportUnitCostCny()).isEqualTo(0.03625);
        assertThat(ue.proStressTest().typicalMonthlyCostCny()).isEqualTo(1.5406);
        assertThat(ue.proStressTest().typicalGrossMarginPct()).isEqualTo(94.69);
        assertThat(ue.proStressTest().fullLoadMonthlyCostCny()).isEqualTo(48.9384);
        assertThat(ue.proStressTest().fullLoadGrossMarginPct()).isEqualTo(-68.75);
    }
}
