package com.pulsehub.api.repository;

import com.pulsehub.api.domain.RedemptionCodeDocument;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code redemption_codes}.
 */
public interface RedemptionCodeRepository extends MongoRepository<RedemptionCodeDocument, String> {

    Optional<RedemptionCodeDocument> findByCodeId(String codeId);

    Optional<RedemptionCodeDocument> findByCodeHash(String codeHash);
}
