package com.pulsehub.api.repository;

import com.pulsehub.api.domain.SensitiveWordRuleDocument;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface SensitiveWordRuleRepository extends MongoRepository<SensitiveWordRuleDocument, String> {

    Optional<SensitiveWordRuleDocument> findByRuleId(String ruleId);

    Optional<SensitiveWordRuleDocument> findByTermAndRuleType(String term, String ruleType);

    List<SensitiveWordRuleDocument> findByEnabledTrue();
}
