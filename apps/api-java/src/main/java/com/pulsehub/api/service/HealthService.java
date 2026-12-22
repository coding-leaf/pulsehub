package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminSystemHealthPayload.DependencyStatus;
import com.pulsehub.api.api.dto.HealthResponse;
import com.pulsehub.api.config.PulseHubProperties;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Control-plane health status provider delegating probes to {@link OpsSignalEvaluator}.
 * Gracefully reports {@code UNKNOWN} in sliced tests where store beans are absent.
 */
@Service
public class HealthService {

    public static final String STATUS_UP = "UP";
    public static final String STATUS_DOWN = "DOWN";
    public static final String STATUS_UNKNOWN = "UNKNOWN";
    public static final String STATUS_DEGRADED = "DEGRADED";

    private final PulseHubProperties properties;
    private final MongoTemplate mongoTemplate;
    private final StringRedisTemplate redisTemplate;

    public HealthService(PulseHubProperties properties) {
        this(properties, (MongoTemplate) null, (StringRedisTemplate) null);
    }

    @Autowired
    public HealthService(
            PulseHubProperties properties,
            ObjectProvider<MongoTemplate> mongoTemplateProvider,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider
    ) {
        this(
                properties,
                mongoTemplateProvider != null ? mongoTemplateProvider.getIfAvailable() : null,
                redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null
        );
    }

    public HealthService(
            PulseHubProperties properties,
            MongoTemplate mongoTemplate,
            StringRedisTemplate redisTemplate
    ) {
        this.properties = properties;
        this.mongoTemplate = mongoTemplate;
        this.redisTemplate = redisTemplate;
    }

    public HealthResponse getHealth() {
        DependencyStatus mongoStatus = OpsSignalEvaluator.probeMongo(mongoTemplate);
        DependencyStatus redisStatus = OpsSignalEvaluator.probeRedis(redisTemplate);
        String overall = (STATUS_DOWN.equals(mongoStatus.status()) || STATUS_DOWN.equals(redisStatus.status()))
                ? STATUS_DEGRADED
                : STATUS_UP;

        Map<String, String> dependencies = new LinkedHashMap<>();
        dependencies.put("mongo", mongoStatus.status());
        dependencies.put("redis", redisStatus.status());

        return new HealthResponse(
                "pulsehub-api",
                overall,
                properties.version(),
                properties.env(),
                properties.nosqlMode(),
                dependencies
        );
    }
}
