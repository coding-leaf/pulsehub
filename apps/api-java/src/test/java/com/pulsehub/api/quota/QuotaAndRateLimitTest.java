package com.pulsehub.api.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.pulsehub.api.api.dto.QuotaItemResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.QuotaUsageDocument;
import com.pulsehub.api.ratelimit.RateLimitPolicy;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.QuotaUsageRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

class QuotaAndRateLimitTest {

    private static final PulseHubProperties PROPS = new PulseHubProperties(
            "0.1.0", "test", "nosql", null, null, null, null, null, null, null
    );

    @Test
    void quotaServiceConsumesAtomicallyAndThrowsWhenExhausted() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        QuotaUsageRepository repo = mock(QuotaUsageRepository.class);
        QuotaService quotaService = new QuotaService(mongoTemplate, repo, PROPS);

        QuotaUsageDocument incremented = new QuotaUsageDocument(
                "id1", "usr_1", QuotaService.todayUtc(), "radar_matches", 1, 100, Instant.now(), "0.3"
        );
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(QuotaUsageDocument.class)))
                .thenReturn(incremented)
                .thenReturn(null);

        QuotaUsageDocument result = quotaService.consume("usr_1", "beta_free", QuotaMetric.RADAR_MATCHES);
        assertThat(result.used()).isEqualTo(1);
        assertThat(result.limit()).isEqualTo(100);

        assertThatThrownBy(() -> quotaService.consume("usr_1", "beta_free", QuotaMetric.RADAR_MATCHES))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.QUOTA_EXCEEDED);
    }

    @Test
    void quotaServiceRefundDecrementsAtomicallyOnlyWhenUsedPositive() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        QuotaUsageRepository repo = mock(QuotaUsageRepository.class);
        QuotaService quotaService = new QuotaService(mongoTemplate, repo, PROPS);

        String day = QuotaService.todayUtc();
        QuotaUsageDocument decremented = new QuotaUsageDocument(
                "id1", "usr_1", day, "radar_digests", 0, 10, Instant.now(), "1.0"
        );
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(QuotaUsageDocument.class)))
                .thenReturn(decremented)
                .thenReturn(null);

        assertThat(quotaService.refund("usr_1", day, QuotaMetric.RADAR_DIGESTS)).isTrue();
        assertThat(quotaService.refund("usr_1", day, QuotaMetric.RADAR_DIGESTS)).isFalse();
        assertThat(quotaService.refund("", day, QuotaMetric.RADAR_DIGESTS)).isFalse();
        assertThat(quotaService.refund("usr_1", null, QuotaMetric.RADAR_DIGESTS)).isFalse();
        assertThat(quotaService.refund("usr_1", day, null)).isFalse();
    }

    @Test
    void quotaServiceReturnsAllFourMetricsWithDefaults() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        QuotaUsageRepository repo = mock(QuotaUsageRepository.class);
        when(repo.findByUserIdAndDay(eq("usr_1"), any()))
                .thenReturn(List.of(new QuotaUsageDocument(
                        "1", "usr_1", QuotaService.todayUtc(), "exports", 7, 30, Instant.now(), "0.3"
                )));

        QuotaService quotaService = new QuotaService(mongoTemplate, repo, PROPS);
        List<QuotaItemResponse> quotas = quotaService.getTodayQuotas("usr_1", "beta_free");

        assertThat(quotas).hasSize(6);
        assertThat(quotas).anySatisfy(q -> {
            assertThat(q.metric()).isEqualTo("radar_matches");
            assertThat(q.used()).isZero();
            assertThat(q.limit()).isEqualTo(100);
        });
        assertThat(quotas).anySatisfy(q -> {
            assertThat(q.metric()).isEqualTo("exports");
            assertThat(q.used()).isEqualTo(7);
            assertThat(q.limit()).isEqualTo(30);
        });
        assertThat(quotas).anySatisfy(q -> {
            assertThat(q.metric()).isEqualTo("ai_qa");
            assertThat(q.used()).isZero();
            assertThat(q.limit()).isEqualTo(20);
        });
        assertThat(quotas).anySatisfy(q -> {
            assertThat(q.metric()).isEqualTo("radar_digests");
            assertThat(q.used()).isZero();
            assertThat(q.limit()).isEqualTo(10);
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    void slidingWindowRateLimiterEnforcesLuaScriptAndLocalFallback() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        SlidingWindowRateLimiter limiter = new SlidingWindowRateLimiter(redisTemplate);
        RateLimitPolicy policy = new RateLimitPolicy("test_scope", 2, Duration.ofMinutes(1));

        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenReturn(1L)
                .thenReturn(0L);

        limiter.checkAllowed(policy, "127.0.0.1");

        assertThatThrownBy(() -> limiter.checkAllowed(policy, "127.0.0.1"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.RATE_LIMITED);

        // Local fallback when Redis throws
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("redis down"));

        limiter.checkAllowed(policy, "fallback-ip");
        limiter.checkAllowed(policy, "fallback-ip");
        assertThatThrownBy(() -> limiter.checkAllowed(policy, "fallback-ip"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.RATE_LIMITED);
    }
}
