package com.pulsehub.api.repository;

import com.pulsehub.api.domain.NotificationChannelDocument;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code notification_channels}.
 */
public interface NotificationChannelRepository extends MongoRepository<NotificationChannelDocument, String> {

    List<NotificationChannelDocument> findByUserIdOrderByCreatedAtAsc(String userId);

    List<NotificationChannelDocument> findByUserIdAndEnabledTrueOrderByCreatedAtAsc(String userId);

    Optional<NotificationChannelDocument> findByChannelConfigIdAndUserId(String channelConfigId, String userId);

    boolean existsByUserIdAndChannelType(String userId, String channelType);
}
