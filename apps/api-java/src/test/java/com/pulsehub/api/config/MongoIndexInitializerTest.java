package com.pulsehub.api.config;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexDefinition;
import org.springframework.data.mongodb.core.index.IndexOperations;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MongoIndexInitializerTest {

    @Test
    void ensuresRadarRulesScheduleEnabledCompositeIndexAlignedWithContract() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        IndexOperations genericOps = mock(IndexOperations.class);
        IndexOperations radarOps = mock(IndexOperations.class);

        when(mongoTemplate.indexOps(anyString())).thenReturn(genericOps);
        when(mongoTemplate.indexOps("radar_rules")).thenReturn(radarOps);

        MongoIndexInitializer initializer = new MongoIndexInitializer(mongoTemplate);
        initializer.ensureIndexes();

        ArgumentCaptor<IndexDefinition> captor = ArgumentCaptor.forClass(IndexDefinition.class);
        verify(radarOps, atLeastOnce()).ensureIndex(captor.capture());

        List<IndexDefinition> definitions = captor.getAllValues();
        Set<String> indexNames = definitions.stream()
                .map(def -> def.getIndexOptions().getString("name"))
                .collect(Collectors.toSet());

        assertEquals(
                Set.of("uk_radar_id", "idx_user_enabled", "idx_user_origin", "idx_schedule_enabled"),
                indexNames
        );

        IndexDefinition scheduleIdx = definitions.stream()
                .filter(def -> "idx_schedule_enabled".equals(def.getIndexOptions().getString("name")))
                .findFirst()
                .orElseThrow();
        assertEquals(1, scheduleIdx.getIndexKeys().getInteger("enabled"));
        assertEquals(1, scheduleIdx.getIndexKeys().getInteger("digest_schedule_enabled"));
        assertTrue(indexNames.contains("idx_schedule_enabled"));
    }

    @Test
    void ensuresSlice13AdminAuditLogsIndexesAnd180DayTtl() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        IndexOperations genericOps = mock(IndexOperations.class);
        IndexOperations auditOps = mock(IndexOperations.class);

        when(mongoTemplate.indexOps(anyString())).thenReturn(genericOps);
        when(mongoTemplate.indexOps("admin_audit_logs")).thenReturn(auditOps);

        MongoIndexInitializer initializer = new MongoIndexInitializer(mongoTemplate);
        initializer.ensureIndexes();

        ArgumentCaptor<IndexDefinition> captor = ArgumentCaptor.forClass(IndexDefinition.class);
        verify(auditOps, atLeastOnce()).ensureIndex(captor.capture());

        List<IndexDefinition> definitions = captor.getAllValues();
        Set<String> indexNames = definitions.stream()
                .map(def -> def.getIndexOptions().getString("name"))
                .collect(Collectors.toSet());

        assertEquals(
                Set.of("uk_audit_id", "idx_created_at", "idx_action_created", "idx_actor_created", "ttl_created_at"),
                indexNames
        );

        IndexDefinition uniqueIdx = definitions.stream()
                .filter(def -> "uk_audit_id".equals(def.getIndexOptions().getString("name")))
                .findFirst()
                .orElseThrow();
        assertTrue(Boolean.TRUE.equals(uniqueIdx.getIndexOptions().getBoolean("unique")));

        IndexDefinition ttlIdx = definitions.stream()
                .filter(def -> "ttl_created_at".equals(def.getIndexOptions().getString("name")))
                .findFirst()
                .orElseThrow();
        Number expireAfterSeconds = (Number) ttlIdx.getIndexOptions().get("expireAfterSeconds");
        assertEquals(15552000L, expireAfterSeconds.longValue());
    }

    @Test
    void ensuresSlice14DeliveryLogsAndQuotaUsageTtlIndexes() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        IndexOperations genericOps = mock(IndexOperations.class);
        IndexOperations deliveryOps = mock(IndexOperations.class);
        IndexOperations quotaOps = mock(IndexOperations.class);

        when(mongoTemplate.indexOps(anyString())).thenReturn(genericOps);
        when(mongoTemplate.indexOps("delivery_logs")).thenReturn(deliveryOps);
        when(mongoTemplate.indexOps("quota_usage")).thenReturn(quotaOps);

        MongoIndexInitializer initializer = new MongoIndexInitializer(mongoTemplate);
        initializer.ensureIndexes();

        ArgumentCaptor<IndexDefinition> deliveryCaptor = ArgumentCaptor.forClass(IndexDefinition.class);
        verify(deliveryOps, atLeastOnce()).ensureIndex(deliveryCaptor.capture());
        IndexDefinition deliveryTtl = deliveryCaptor.getAllValues().stream()
                .filter(def -> "ttl_created_at".equals(def.getIndexOptions().getString("name")))
                .findFirst()
                .orElseThrow();
        assertEquals(7776000L, ((Number) deliveryTtl.getIndexOptions().get("expireAfterSeconds")).longValue());

        ArgumentCaptor<IndexDefinition> quotaCaptor = ArgumentCaptor.forClass(IndexDefinition.class);
        verify(quotaOps, atLeastOnce()).ensureIndex(quotaCaptor.capture());
        IndexDefinition quotaTtl = quotaCaptor.getAllValues().stream()
                .filter(def -> "ttl_updated_at".equals(def.getIndexOptions().getString("name")))
                .findFirst()
                .orElseThrow();
        Number expireAfter = ((Number) quotaTtl.getIndexOptions().get("expireAfterSeconds"));
        assertEquals(15552000L, expireAfter.longValue());
    }

    @Test
    void ensuresSlice16bApiKeysIndexes() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        IndexOperations genericOps = mock(IndexOperations.class);
        IndexOperations apiKeysOps = mock(IndexOperations.class);

        when(mongoTemplate.indexOps(anyString())).thenReturn(genericOps);
        when(mongoTemplate.indexOps("api_keys")).thenReturn(apiKeysOps);

        MongoIndexInitializer initializer = new MongoIndexInitializer(mongoTemplate);
        initializer.ensureIndexes();

        ArgumentCaptor<IndexDefinition> captor = ArgumentCaptor.forClass(IndexDefinition.class);
        verify(apiKeysOps, atLeastOnce()).ensureIndex(captor.capture());

        List<IndexDefinition> definitions = captor.getAllValues();
        Set<String> indexNames = definitions.stream()
                .map(def -> def.getIndexOptions().getString("name"))
                .collect(Collectors.toSet());

        assertEquals(Set.of("uk_key_id", "uk_key_hash", "idx_user_status_created"), indexNames);

        for (String uniqueName : Set.of("uk_key_id", "uk_key_hash")) {
            IndexDefinition uniqueIdx = definitions.stream()
                    .filter(def -> uniqueName.equals(def.getIndexOptions().getString("name")))
                    .findFirst()
                    .orElseThrow();
            assertTrue(Boolean.TRUE.equals(uniqueIdx.getIndexOptions().getBoolean("unique")));
        }

        IndexDefinition compositeIdx = definitions.stream()
                .filter(def -> "idx_user_status_created".equals(def.getIndexOptions().getString("name")))
                .findFirst()
                .orElseThrow();
        assertEquals(1, compositeIdx.getIndexKeys().getInteger("user_id"));
        assertEquals(1, compositeIdx.getIndexKeys().getInteger("status"));
        assertEquals(-1, compositeIdx.getIndexKeys().getInteger("created_at"));
    }
}
