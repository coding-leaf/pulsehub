package com.pulsehub.api.repository;

import com.pulsehub.api.domain.ChannelDocument;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository skeleton for configurable channels (M2/M5).
 */
public interface ChannelRepository extends MongoRepository<ChannelDocument, String> {

    Optional<ChannelDocument> findByChannelKey(String channelKey);
}
