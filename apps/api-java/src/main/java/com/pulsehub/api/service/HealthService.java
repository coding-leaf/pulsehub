package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.HealthResponse;
import com.pulsehub.api.config.PulseHubProperties;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Control-plane health status provider with real lightweight MongoDB & Redis probing.
 * Gracefully reports {@code UNKNOWN} in sliced tests where store beans are absent.
 */
@Service
public class HealthService {

    public static final String STATUS_UP = "UP";
    public static final String STATUS_DOWN = "DOWN";
    public static final String STATUS_UNKNOWN = "UNKNOWN";
    public static final String STATUS_DEGRADED = "DEGRADED";

    private static final Logger log = LoggerFactory.getLogger(HealthService.class);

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
        String mongoStatus = probeMongo();
        String redisStatus = probeRedis();
        String overall = (STATUS_DOWN.equals(mongoStatus) || STATUS_DOWN.equals(redisStatus))
                ? STATUS_DEGRADED
                : STATUS_UP;

        Map<String, String> dependencies = new LinkedHashMap<>();
        dependencies.put("mongo", mongoStatus);
        dependencies.put("redis", redisStatus);

        return new HealthResponse(
                "pulsehub-api",
                overall,
                properties.version(),
                properties.env(),
                properties.nosqlMode(),
                dependencies
        );
    }

    private String probeMongo() {
        if (mongoTemplate == null) {
            return STATUS_UNKNOWN;
        }
        try {
            mongoTemplate.getDb().runCommand(new Document("ping", 1));
            return STATUS_UP;
        } catch (Exception ex) {
            log.warn("MongoDB health ping failed: {}", ex.getMessage());
            return STATUS_DOWN;
        }
    }

    private String probeRedis() {
        if (redisTemplate == null) {
            return STATUS_UNKNOWN;
        }
        try {
            String pong = redisTemplate.execute((RedisCallback<String>) connection -> connection.ping());
            return (pong != null && !pong.isBlank()) ? STATUS_UP : STATUS_DOWN;
        } catch (Exception ex) {
            log.warn("Redis health ping failed: {}", ex.getMessage());
            return STATUS_DOWN;
        }
    }
}
