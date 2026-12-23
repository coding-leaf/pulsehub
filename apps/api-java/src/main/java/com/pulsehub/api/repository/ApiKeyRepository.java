package com.pulsehub.api.repository;

import com.pulsehub.api.domain.ApiKeyDocument;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code api_keys}.
 */
public interface ApiKeyRepository extends MongoRepository<ApiKeyDocument, String> {

    Optional<ApiKeyDocument> findByKeyHash(String keyHash);

    Optional<ApiKeyDocument> findByKeyIdAndUserId(String keyId, String userId);

    List<ApiKeyDocument> findByUserIdOrderByCreatedAtDesc(String userId);

    long countByUserIdAndStatus(String userId, String status);
}
