package com.pulsehub.api.repository;

import com.pulsehub.api.domain.ReportShareDocument;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code report_shares}.
 */
public interface ReportShareRepository extends MongoRepository<ReportShareDocument, String> {

    Optional<ReportShareDocument> findByShareIdAndReportIdAndUserId(String shareId, String reportId, String userId);

    Optional<ReportShareDocument> findByTokenHash(String tokenHash);

    List<ReportShareDocument> findByReportIdAndUserIdOrderByCreatedAtDesc(String reportId, String userId);

    List<ReportShareDocument> findByReportIdInAndStatus(Collection<String> reportIds, String status);

    long countByReportIdAndStatus(String reportId, String status);
}
