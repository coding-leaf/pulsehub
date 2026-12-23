package com.pulsehub.api.repository;

import com.pulsehub.api.domain.ReportTemplateDocument;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code report_templates}.
 */
public interface ReportTemplateRepository extends MongoRepository<ReportTemplateDocument, String> {

    List<ReportTemplateDocument> findByUserIdOrderByUpdatedAtDesc(String userId);

    Optional<ReportTemplateDocument> findByTemplateIdAndUserId(String templateId, String userId);

    long countByUserId(String userId);
}
