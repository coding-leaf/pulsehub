package com.pulsehub.api.service;

import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.repository.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Resolves a user's live effective plan tier and expiry (eliminating static JWT drift).
 * Uses a 60s Redis cache (with local TTL fallback when Redis is absent/unavailable),
 * atomically downgrades expired {@code pro} plans back to {@code beta_free}, and supports
 * explicit cache eviction after redemption or admin plan updates.
 */
@Service
public class EffectivePlanService {

    private static final Logger log = LoggerFactory.getLogger(EffectivePlanService.class);
    public static final String PLAN_FREE = "beta_free";
    public static final String PLAN_PRO = "pro";
    private static final String CACHE_KEY_PREFIX = "pulse:auth:plan:";
    private static final Duration DEFAULT_CACHE_TTL = Duration.ofSeconds(60);
    private static final String PERMANENT_SENTINEL = "perm";

    private final UserRepository userRepository;
    private final MongoTemplate mongoTemplate;
    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<String, CachedPlan> localCache = new ConcurrentHashMap<>();

    @Autowired
    public EffectivePlanService(
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider
    ) {
        this(
                userRepository,
                mongoTemplate,
                redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null
        );
    }

    public EffectivePlanService(
            UserRepository userRepository,
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate
    ) {
        this.userRepository = userRepository;
        this.mongoTemplate = mongoTemplate;
        this.redisTemplate = redisTemplate;
    }

    public EffectivePlan resolve(String userId) {
        return resolve(userId, PLAN_FREE);
    }

    public EffectivePlan resolve(String userId, String fallbackPlanTier) {
        if (userId == null || userId.isBlank()) {
            return EffectivePlan.of(fallbackPlanTier, null);
        }
        String normalizedUserId = userId.trim();
        Instant now = Instant.now();

        EffectivePlan cached = readCache(normalizedUserId, now);
        if (cached != null) {
            return cached;
        }

        if (userRepository == null) {
            return EffectivePlan.of(fallbackPlanTier, null);
        }

        Optional<UserDocument> userOpt = userRepository.findByUserId(normalizedUserId);
        if (userOpt.isEmpty()) {
            return EffectivePlan.of(fallbackPlanTier, null);
        }
        UserDocument user = userOpt.get();
        EffectivePlan resolved = resolveFromUser(user, now);
        writeCache(normalizedUserId, resolved, now);
        return resolved;
    }

    public EffectivePlan resolveFromUser(UserDocument user) {
        return resolveFromUser(user, Instant.now());
    }

    public EffectivePlan resolveFromUser(UserDocument user, Instant now) {
        if (user == null) {
            return EffectivePlan.free();
        }
        if (!PLAN_PRO.equalsIgnoreCase(user.planTier())) {
            return EffectivePlan.free();
        }
        Instant expiresAt = user.planExpiresAt();
        if (expiresAt == null) {
            return EffectivePlan.of(PLAN_PRO, null);
        }
        if (!expiresAt.isBefore(now)) {
            return EffectivePlan.of(PLAN_PRO, expiresAt);
        }

        // Expired Pro -> atomically downgrade only if still expired (protects concurrent extension).
        UserDocument downgraded = tryAtomicDowngrade(user.userId(), now);
        if (downgraded != null) {
            evict(user.userId());
            return EffectivePlan.of(downgraded.planTier(), downgraded.planExpiresAt());
        }

        // Either another thread just extended the plan or MongoTemplate is mocked in tests.
        if (userRepository != null) {
            Optional<UserDocument> refreshed = userRepository.findByUserId(user.userId());
            if (refreshed.isPresent()) {
                UserDocument latest = refreshed.get();
                if (PLAN_PRO.equalsIgnoreCase(latest.planTier())
                        && (latest.planExpiresAt() == null || !latest.planExpiresAt().isBefore(now))) {
                    return EffectivePlan.of(latest.planTier(), latest.planExpiresAt());
                }
            }
        }
        evict(user.userId());
        return EffectivePlan.free();
    }

    public String resolvePlanTier(String userId, String fallbackPlanTier) {
        return resolve(userId, fallbackPlanTier).planTier();
    }

    public void evict(String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        String normalizedUserId = userId.trim();
        localCache.remove(normalizedUserId);
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(CACHE_KEY_PREFIX + normalizedUserId);
            } catch (Exception ex) {
                log.warn("Redis unavailable while evicting plan cache for user_id={}: {}",
                        normalizedUserId, ex.getMessage());
            }
        }
    }

    private UserDocument tryAtomicDowngrade(String userId, Instant now) {
        if (mongoTemplate == null || userId == null || userId.isBlank()) {
            return null;
        }
        try {
            Query expiredQuery = Query.query(Criteria.where("user_id").is(userId)
                    .and("plan_tier").is(PLAN_PRO)
                    .and("plan_expires_at").lt(Date.from(now)));
            Update downgrade = new Update()
                    .set("plan_tier", PLAN_FREE)
                    .set("plan_expires_at", null)
                    .set("updated_at", Date.from(now));
            return mongoTemplate.findAndModify(
                    expiredQuery,
                    downgrade,
                    FindAndModifyOptions.options().returnNew(true),
                    UserDocument.class
            );
        } catch (Exception ex) {
            log.warn("Atomic plan downgrade failed for user_id={}: {}", userId, ex.getMessage());
            return null;
        }
    }

    private EffectivePlan readCache(String userId, Instant now) {
        if (redisTemplate != null) {
            try {
                String raw = redisTemplate.opsForValue().get(CACHE_KEY_PREFIX + userId);
                EffectivePlan parsed = deserialize(raw);
                if (parsed != null) {
                    if (parsed.isExpiredAt(now)) {
                        evict(userId);
                        return null;
                    }
                    return parsed;
                }
                return null;
            } catch (Exception ex) {
                log.warn("Redis unavailable while reading plan cache for user_id={}; using local fallback: {}",
                        userId, ex.getMessage());
            }
        }

        CachedPlan local = localCache.get(userId);
        if (local == null) {
            return null;
        }
        if (!local.cacheExpiresAt().isAfter(now) || local.plan().isExpiredAt(now)) {
            localCache.remove(userId, local);
            return null;
        }
        return local.plan();
    }

    private void writeCache(String userId, EffectivePlan plan, Instant now) {
        Duration ttl = computeCacheTtl(plan, now);
        if (ttl.isZero() || ttl.isNegative()) {
            return;
        }
        if (redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(CACHE_KEY_PREFIX + userId, serialize(plan), ttl);
                return;
            } catch (Exception ex) {
                log.warn("Redis unavailable while writing plan cache for user_id={}; using local fallback: {}",
                        userId, ex.getMessage());
            }
        }
        localCache.put(userId, new CachedPlan(plan, now.plus(ttl)));
    }

    private static Duration computeCacheTtl(EffectivePlan plan, Instant now) {
        if (plan.planExpiresAt() == null) {
            return DEFAULT_CACHE_TTL;
        }
        long remainingSeconds = Duration.between(now, plan.planExpiresAt()).getSeconds();
        if (remainingSeconds <= 0L) {
            return Duration.ZERO;
        }
        return Duration.ofSeconds(Math.min(DEFAULT_CACHE_TTL.getSeconds(), remainingSeconds));
    }

    private static String serialize(EffectivePlan plan) {
        if (!PLAN_PRO.equals(plan.planTier())) {
            return PLAN_FREE;
        }
        if (plan.planExpiresAt() == null) {
            return PLAN_PRO + "|" + PERMANENT_SENTINEL;
        }
        return PLAN_PRO + "|" + plan.planExpiresAt().toEpochMilli();
    }

    private static EffectivePlan deserialize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (PLAN_FREE.equalsIgnoreCase(trimmed)) {
            return EffectivePlan.free();
        }
        String[] parts = trimmed.split("\\|", 2);
        if (parts.length == 2 && PLAN_PRO.equalsIgnoreCase(parts[0])) {
            if (PERMANENT_SENTINEL.equals(parts[1])) {
                return EffectivePlan.of(PLAN_PRO, null);
            }
            try {
                long epochMs = Long.parseLong(parts[1]);
                return EffectivePlan.of(PLAN_PRO, Instant.ofEpochMilli(epochMs));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public record EffectivePlan(String planTier, Instant planExpiresAt, boolean isPermanent) {

        public static EffectivePlan free() {
            return new EffectivePlan(PLAN_FREE, null, false);
        }

        public static EffectivePlan of(String planTier, Instant planExpiresAt) {
            String normalized = PLAN_PRO.equalsIgnoreCase(planTier) ? PLAN_PRO : PLAN_FREE;
            Instant normalizedExpiry = PLAN_PRO.equals(normalized) ? planExpiresAt : null;
            boolean permanent = PLAN_PRO.equals(normalized) && normalizedExpiry == null;
            return new EffectivePlan(normalized, normalizedExpiry, permanent);
        }

        public boolean isExpiredAt(Instant now) {
            return PLAN_PRO.equals(planTier) && planExpiresAt != null && planExpiresAt.isBefore(now);
        }
    }

    private record CachedPlan(EffectivePlan plan, Instant cacheExpiresAt) {
    }
}
