package com.pulsehub.api.security;

import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.UserRepository;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Idempotently bootstraps an admin account ONLY when both
 * {@code PULSEHUB_BOOTSTRAP_ADMIN_EMAIL} and {@code PULSEHUB_BOOTSTRAP_ADMIN_PASSWORD}
 * are explicitly provided. Never uses a hardcoded default password.
 */
@Component
public class BootstrapAdminInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminInitializer.class);

    private final PulseHubProperties properties;
    private final UserRepository userRepository;
    private final NotificationChannelRepository notificationChannelRepository;
    private final PasswordHasher passwordHasher;
    private final SecureRandom secureRandom = new SecureRandom();

    public BootstrapAdminInitializer(
            PulseHubProperties properties,
            UserRepository userRepository,
            NotificationChannelRepository notificationChannelRepository,
            PasswordHasher passwordHasher
    ) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.notificationChannelRepository = notificationChannelRepository;
        this.passwordHasher = passwordHasher;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            ensureBootstrapAdmin();
        } catch (Exception ex) {
            log.warn("Deferred bootstrap admin check due to startup error: {}", ex.getMessage());
        }
    }

    public void ensureBootstrapAdmin() {
        PulseHubProperties.SecurityProperties sec = properties.security();
        String rawEmail = sec.bootstrapAdminEmail();
        String rawPassword = sec.bootstrapAdminPassword();
        if (rawEmail == null || rawEmail.isBlank() || rawPassword == null || rawPassword.isBlank()) {
            return;
        }
        String email = rawEmail.trim().toLowerCase(Locale.ROOT);
        Instant now = Instant.now();

        Optional<UserDocument> existingOpt = userRepository.findByEmail(email);
        UserDocument adminUser;
        if (existingOpt.isPresent()) {
            UserDocument existing = existingOpt.get();
            String rssToken = (existing.rssToken() != null && !existing.rssToken().isBlank())
                    ? existing.rssToken()
                    : generateHexToken(32);
            boolean needsUpdate = !"admin".equals(existing.role())
                    || !"active".equals(existing.status())
                    || !rssToken.equals(existing.rssToken())
                    || !Boolean.TRUE.equals(existing.emailVerified())
                    || existing.tokenVersion() == null
                    || existing.tokenVersion() <= 0L;
            if (!needsUpdate) {
                adminUser = existing;
            } else {
                adminUser = new UserDocument(
                        existing.id(),
                        existing.userId(),
                        existing.workspaceId() != null ? existing.workspaceId() : existing.userId(),
                        existing.email(),
                        existing.displayName(),
                        existing.passwordHash(),
                        "admin",
                        existing.planTier() != null ? existing.planTier() : "pro",
                        existing.preferredChannels() != null ? existing.preferredChannels() : List.of(),
                        rssToken,
                        "active",
                        existing.createdAt() != null ? existing.createdAt() : now,
                        now,
                        "0.7",
                        Boolean.TRUE,
                        existing.effectiveTokenVersion(),
                        existing.passwordUpdatedAt()
                );
                adminUser = userRepository.save(adminUser);
                log.info("Ensured bootstrap admin privileges for user_id={}", adminUser.userId());
            }
        } else {
            String userId = "usr_" + generateHexToken(12);
            adminUser = new UserDocument(
                    null,
                    userId,
                    userId,
                    email,
                    "PulseHub Admin",
                    passwordHasher.hash(rawPassword),
                    "admin",
                    "pro",
                    List.of(),
                    generateHexToken(32),
                    "active",
                    now,
                    now,
                    "0.7",
                    Boolean.TRUE,
                    1L,
                    now
            );
            adminUser = userRepository.save(adminUser);
            log.info("Created bootstrap admin account user_id={}", adminUser.userId());
        }

        if (!notificationChannelRepository.existsByUserIdAndChannelType(adminUser.userId(), "in_app")) {
            notificationChannelRepository.save(new NotificationChannelDocument(
                    null,
                    "nch_" + generateHexToken(12),
                    adminUser.userId(),
                    adminUser.workspaceId(),
                    "in_app",
                    "站内消息中心",
                    "站内消息中心",
                    null,
                    true,
                    true,
                    now,
                    now,
                    "0.3"
            ));
        }
    }

    private String generateHexToken(int numBytes) {
        byte[] bytes = new byte[numBytes];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
