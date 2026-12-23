package com.pulsehub.api.repository;

import com.pulsehub.api.domain.IntelReportDocument;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code intel_reports}.
 */
public interface IntelReportRepository extends MongoRepository<IntelReportDocument, String> {

    Optional<IntelReportDocument> findByReportId(String reportId);

    Optional<IntelReportDocument> findByReportIdAndUserId(String reportId, String userId);

    List<IntelReportDocument> findByReportIdInAndUserId(Collection<String> reportIds, String userId);

    Page<IntelReportDocument> findByUserIdOrderByUpdatedAtDesc(String userId, Pageable pageable);

    long countByUserId(String userId);
}
