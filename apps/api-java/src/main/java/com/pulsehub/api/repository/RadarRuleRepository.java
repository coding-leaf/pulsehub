package com.pulsehub.api.repository;

import com.pulsehub.api.domain.RadarRuleDocument;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code radar_rules}.
 */
public interface RadarRuleRepository extends MongoRepository<RadarRuleDocument, String> {

    List<RadarRuleDocument> findByUserIdOrderByCreatedAtDesc(String userId);

    Optional<RadarRuleDocument> findByRadarIdAndUserId(String radarId, String userId);

    long countByUserId(String userId);

    long countByEnabledTrue();
}
