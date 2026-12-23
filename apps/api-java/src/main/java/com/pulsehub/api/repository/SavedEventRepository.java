package com.pulsehub.api.repository;

import com.pulsehub.api.domain.SavedEventDocument;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface SavedEventRepository extends MongoRepository<SavedEventDocument, String> {

    Optional<SavedEventDocument> findBySavedIdAndUserId(String savedId, String userId);

    Optional<SavedEventDocument> findByUserIdAndEventId(String userId, String eventId);

    List<SavedEventDocument> findByUserIdOrderByPinnedDescUpdatedAtDesc(String userId);

    List<SavedEventDocument> findByUserIdAndEventIdIn(String userId, Collection<String> eventIds);
}
