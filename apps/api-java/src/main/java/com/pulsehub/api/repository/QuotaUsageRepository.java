package com.pulsehub.api.repository;

import com.pulsehub.api.domain.QuotaUsageDocument;
import java.util.List;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code quota_usage}.
 */
public interface QuotaUsageRepository extends MongoRepository<QuotaUsageDocument, String> {

    List<QuotaUsageDocument> findByUserIdAndDay(String userId, String day);
}
