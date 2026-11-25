package com.pulsehub.api.repository;

import com.pulsehub.api.domain.ChannelDocument;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for configurable compliance channels.
 */
public interface ChannelRepository extends MongoRepository<ChannelDocument, String> {

    Optional<ChannelDocument> findByChannelKey(String channelKey);

    List<ChannelDocument> findByEnabledTrueOrderBySortOrderAsc();
}
