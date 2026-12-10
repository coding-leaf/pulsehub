package com.pulsehub.api.repository;

import com.pulsehub.api.domain.QaLogDocument;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code qa_logs}.
 */
public interface QaLogRepository extends MongoRepository<QaLogDocument, String> {

    List<QaLogDocument> findByUserIdAndScopeTypeOrderByCreatedAtDesc(
            String userId,
            String scopeType,
            Pageable pageable
    );

    List<QaLogDocument> findByUserIdAndScopeTypeAndScopeIdOrderByCreatedAtDesc(
            String userId,
            String scopeType,
            String scopeId,
            Pageable pageable
    );
}
