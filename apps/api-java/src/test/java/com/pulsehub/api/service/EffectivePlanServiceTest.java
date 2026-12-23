package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.service.EffectivePlanService.EffectivePlan;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class EffectivePlanServiceTest {

    private UserRepository userRepository;
    private MongoTemplate mongoTemplate;
    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private EffectivePlanService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        userRepository = mock(UserRepository.class);
        mongoTemplate = mock(MongoTemplate.class);
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        service = new EffectivePlanService(userRepository, mongoTemplate, redisTemplate);
    }

    @Test
    void resolvesFreeAndPermanentProAndCachesInRedis() {
        UserDocument freeUser = sampleUser("usr_free", "beta_free", null);
        when(userRepository.findByUserId("usr_free")).thenReturn(Optional.of(freeUser));

        EffectivePlan freePlan = service.resolve("usr_free");
        assertThat(freePlan.planTier()).isEqualTo("beta_free");
        assertThat(freePlan.planExpiresAt()).isNull();
        assertThat(freePlan.isPermanent()).isFalse();
        verify(valueOps).set(eq("pulse:auth:plan:usr_free"), eq("beta_free"), eq(Duration.ofSeconds(60)));

        UserDocument permPro = sampleUser("usr_perm", "pro", null);
        when(userRepository.findByUserId("usr_perm")).thenReturn(Optional.of(permPro));
        EffectivePlan permPlan = service.resolve("usr_perm");
        assertThat(permPlan.planTier()).isEqualTo("pro");
        assertThat(permPlan.planExpiresAt()).isNull();
        assertThat(permPlan.isPermanent()).isTrue();
        verify(valueOps).set(eq("pulse:auth:plan:usr_perm"), eq("pro|perm"), eq(Duration.ofSeconds(60)));
    }

    @Test
    void returnsActiveProAndCapsCacheTtlToRemainingValidity() {
        Instant expiresAt = Instant.now().plusSeconds(25);
        UserDocument tempPro = sampleUser("usr_temp", "pro", expiresAt);
        when(userRepository.findByUserId("usr_temp")).thenReturn(Optional.of(tempPro));

        EffectivePlan plan = service.resolve("usr_temp");
        assertThat(plan.planTier()).isEqualTo("pro");
        assertThat(plan.isPermanent()).isFalse();
        assertThat(plan.planExpiresAt()).isEqualTo(expiresAt);

        ArgumentCaptor<Duration> ttlCaptor = ArgumentCaptor.forClass(Duration.class);
        verify(valueOps).set(eq("pulse:auth:plan:usr_temp"), eq("pro|" + expiresAt.toEpochMilli()), ttlCaptor.capture());
        assertThat(ttlCaptor.getValue().getSeconds()).isBetween(1L, 25L);
    }

    @Test
    void lazilyDowngradesExpiredProAtomically() {
        Instant past = Instant.now().minusSeconds(120);
        UserDocument expiredPro = sampleUser("usr_exp", "pro", past);
        UserDocument downgradedDoc = expiredPro.withPlan("beta_free", null, Instant.now());

        when(userRepository.findByUserId("usr_exp")).thenReturn(Optional.of(expiredPro));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(UserDocument.class)))
                .thenReturn(downgradedDoc);

        EffectivePlan plan = service.resolve("usr_exp");
        assertThat(plan.planTier()).isEqualTo("beta_free");
        assertThat(plan.planExpiresAt()).isNull();
        assertThat(plan.isPermanent()).isFalse();
        verify(mongoTemplate).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(UserDocument.class));
        verify(redisTemplate).delete("pulse:auth:plan:usr_exp");
    }

    @Test
    void respectsConcurrentExtensionWhenAtomicDowngradeDoesNotMatch() {
        Instant past = Instant.now().minusSeconds(60);
        Instant extended = Instant.now().plus(Duration.ofDays(30));
        UserDocument staleExpired = sampleUser("usr_race", "pro", past);
        UserDocument freshlyExtended = sampleUser("usr_race", "pro", extended);

        when(userRepository.findByUserId("usr_race"))
                .thenReturn(Optional.of(staleExpired))
                .thenReturn(Optional.of(freshlyExtended));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(UserDocument.class)))
                .thenReturn(null);

        EffectivePlan plan = service.resolve("usr_race");
        assertThat(plan.planTier()).isEqualTo("pro");
        assertThat(plan.planExpiresAt()).isEqualTo(extended);
        assertThat(plan.isPermanent()).isFalse();
    }

    @Test
    void fallsBackToLocalCacheWhenRedisUnavailableAndEvictsBoth() {
        UserDocument user = sampleUser("usr_local", "pro", Instant.now().plus(Duration.ofDays(10)));
        when(valueOps.get(any())).thenThrow(new RuntimeException("redis down"));
        doThrow(new RuntimeException("redis down")).when(valueOps).set(any(), any(), any(Duration.class));
        when(userRepository.findByUserId("usr_local")).thenReturn(Optional.of(user));

        EffectivePlan first = service.resolve("usr_local");
        EffectivePlan second = service.resolve("usr_local");
        assertThat(first.planTier()).isEqualTo("pro");
        assertThat(second.planTier()).isEqualTo("pro");
        verify(userRepository, times(1)).findByUserId("usr_local");

        service.evict("usr_local");
        service.resolve("usr_local");
        verify(userRepository, times(2)).findByUserId("usr_local");
    }

    @Test
    void skipsExpiredCachedEntryAndDoesNotTrustStaticFallback() {
        Instant past = Instant.now().minusSeconds(10);
        when(valueOps.get("pulse:auth:plan:usr_cache_exp")).thenReturn("pro|" + past.toEpochMilli());
        UserDocument freeUser = sampleUser("usr_cache_exp", "beta_free", null);
        when(userRepository.findByUserId("usr_cache_exp")).thenReturn(Optional.of(freeUser));

        EffectivePlan plan = service.resolve("usr_cache_exp", "pro");
        assertThat(plan.planTier()).isEqualTo("beta_free");
        verify(redisTemplate).delete("pulse:auth:plan:usr_cache_exp");
        verify(mongoTemplate, never()).findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(UserDocument.class));
    }

    private static UserDocument sampleUser(String userId, String planTier, Instant expiresAt) {
        Instant now = Instant.parse("2026-12-23T08:00:00Z");
        return new UserDocument(
                "mongo_" + userId, userId, userId, userId + "@example.com", "User",
                "hash", "user", planTier, List.of(), "rss_" + userId, "active",
                now, now, "1.0", Boolean.TRUE, 1L, now, expiresAt
        );
    }
}
