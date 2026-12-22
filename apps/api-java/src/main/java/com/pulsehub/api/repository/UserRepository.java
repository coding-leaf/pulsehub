package com.pulsehub.api.repository;

import com.pulsehub.api.domain.UserDocument;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * MongoDB repository for {@code users}.
 */
public interface UserRepository extends MongoRepository<UserDocument, String> {

    Optional<UserDocument> findByUserId(String userId);

    Optional<UserDocument> findByEmail(String email);

    Optional<UserDocument> findByRssToken(String rssToken);

    long countByRoleAndStatus(String role, String status);
}
