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
}
