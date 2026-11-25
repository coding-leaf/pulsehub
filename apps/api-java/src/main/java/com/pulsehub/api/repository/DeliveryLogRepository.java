package com.pulsehub.api.repository;

import com.pulsehub.api.domain.DeliveryLogDocument;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code delivery_logs}.
 */
public interface DeliveryLogRepository extends MongoRepository<DeliveryLogDocument, String> {

    Optional<DeliveryLogDocument> findByDeliveryIdAndUserId(String deliveryId, String userId);

    boolean existsByIdempotencyKey(String idempotencyKey);

    long countByUserIdAndChannelTypeAndReadAtIsNull(String userId, String channelType);

    long countByStatusAndCreatedAtGreaterThanEqual(String status, Instant since);

    List<DeliveryLogDocument> findByUserIdAndStatusOrderByCreatedAtDesc(String userId, String status, Pageable pageable);
}
