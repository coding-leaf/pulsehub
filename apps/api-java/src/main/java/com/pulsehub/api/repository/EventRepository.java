package com.pulsehub.api.repository;

import com.pulsehub.api.domain.EventDocument;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code events}.
 */
public interface EventRepository extends MongoRepository<EventDocument, String> {

    Optional<EventDocument> findByEventIdAndSafetyStatus(String eventId, String safetyStatus);

    List<EventDocument> findByClusterIdInAndSafetyStatus(Collection<String> clusterIds, String safetyStatus);

    List<EventDocument> findByEventIdInAndSafetyStatus(Collection<String> eventIds, String safetyStatus);

    long countBySafetyStatus(String safetyStatus);
}
