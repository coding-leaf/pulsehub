package com.pulsehub.api.repository;

import com.pulsehub.api.domain.PlanOrderDocument;
import java.util.List;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code plan_orders}.
 */
public interface PlanOrderRepository extends MongoRepository<PlanOrderDocument, String> {

    List<PlanOrderDocument> findTop50ByUserIdOrderByCreatedAtDesc(String userId);
}
