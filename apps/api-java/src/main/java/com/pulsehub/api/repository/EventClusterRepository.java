package com.pulsehub.api.repository;

import com.pulsehub.api.domain.EventClusterDocument;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code event_clusters}.
 */
public interface EventClusterRepository extends MongoRepository<EventClusterDocument, String> {

    Optional<EventClusterDocument> findByClusterId(String clusterId);

    List<EventClusterDocument> findByClusterIdIn(Collection<String> clusterIds);

    Optional<EventClusterDocument> findByClusterIdAndSafetyStatus(String clusterId, String safetyStatus);

    long countBySafetyStatus(String safetyStatus);
}
