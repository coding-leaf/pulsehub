package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AuthMeResponse;
import com.pulsehub.api.api.dto.AuthTokenResponse;
import com.pulsehub.api.api.dto.LoginRequest;
import com.pulsehub.api.api.dto.QuotaItemResponse;
import com.pulsehub.api.api.dto.RegisterRequest;
import com.pulsehub.api.api.dto.RssTokenResponse;
import com.pulsehub.api.api.dto.UserProfileResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.security.PasswordHasher;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * Handles user registration, email+password login, profile/quota introspection,
 * and high-entropy RSS token rotation.
 */
@Service
public class AuthService {

    private final UserRepository userRepository;
    private final NotificationChannelRepository notificationChannelRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final PasswordHasher passwordHasher;
    private final JwtTokenProvider jwtTokenProvider;
    private final QuotaService quotaService;
    private final SlidingWindowRateLimiter rateLimiter;
    private final PulseHubProperties properties;
    private final SecureRandom secureRandom = new SecureRandom();

    public AuthService(
            UserRepository userRepository,
            NotificationChannelRepository notificationChannelRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            PasswordHasher passwordHasher,
            JwtTokenProvider jwtTokenProvider,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties
    ) {
        this.userRepository = userRepository;
        this.notificationChannelRepository = notificationChannelRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.passwordHasher = passwordHasher;
        this.jwtTokenProvider = jwtTokenProvider;
        this.quotaService = quotaService;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    public AuthTokenResponse register(RegisterRequest request, String clientIp) {
        rateLimiter.checkAllowed(RateLimitPolicies.AUTH_REGISTER, clientIp);

        String email = normalizeEmail(request.email());
        if (userRepository.findByEmail(email).isPresent()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "email already registered");
        }

        Instant now = Instant.now();
        String userId = "usr_" + generateHexToken(12);
        String displayName = resolveDisplayName(request.displayName(), email);
        UserDocument user = new UserDocument(
                null,
                userId,
                userId,
                email,
                displayName,
                passwordHasher.hash(request.password()),
                "user",
                "beta_free",
                List.of(),
                generateHexToken(32),
                "active",
                now,
                now,
                "0.3"
        );

        UserDocument saved;
        try {
            saved = userRepository.save(user);
        } catch (DuplicateKeyException ex) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "email already registered");
        }

        ensureDefaultInAppChannel(saved, now);
        return issueTokenResponse(saved);
    }

    public AuthTokenResponse login(LoginRequest request, String clientIp) {
        String email = normalizeEmail(request.email());
        rateLimiter.checkAllowed(RateLimitPolicies.AUTH_LOGIN, clientIp + ":" + email);

        UserDocument user = userRepository.findByEmail(email)
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "invalid email or password"));

        if (!passwordHasher.verify(request.password(), user.passwordHash())) {
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "invalid email or password");
        }
        return issueTokenResponse(user);
    }

    public AuthMeResponse getCurrentUser(AuthenticatedUser principal) {
        UserDocument user = userRepository.findByUserId(principal.userId())
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "account unavailable"));

        List<QuotaItemResponse> quotas = quotaService.getTodayQuotas(user.userId(), user.planTier());
        long unreadCount = deliveryLogRepository.countByUserIdAndChannelTypeAndReadAtIsNull(user.userId(), "in_app");
        long radarCount = radarRuleRepository.countByUserId(user.userId());
        int radarLimit = quotaService.getRadarLimit(user.planTier());
        String rssUrl = buildRssUrl(user.rssToken());

        return new AuthMeResponse(toProfile(user), quotas, unreadCount, radarCount, radarLimit, rssUrl);
    }

    public RssTokenResponse rotateRssToken(String userId) {
        rateLimiter.checkAllowed(RateLimitPolicies.RSS_ROTATE, userId);

        UserDocument existing = userRepository.findByUserId(userId)
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "account unavailable"));

        String newToken = generateHexToken(32);
        UserDocument updated = new UserDocument(
                existing.id(),
                existing.userId(),
                existing.workspaceId(),
                existing.email(),
                existing.displayName(),
                existing.passwordHash(),
                existing.role(),
                existing.planTier(),
                existing.preferredChannels(),
                newToken,
                existing.status(),
                existing.createdAt(),
                Instant.now(),
                "0.3"
        );
        userRepository.save(updated);
        return new RssTokenResponse(newToken, buildRssUrl(newToken));
    }

    private AuthTokenResponse issueTokenResponse(UserDocument user) {
        AuthenticatedUser principal = new AuthenticatedUser(
                user.userId(),
                user.email(),
                user.role(),
                user.planTier()
        );
        String token = jwtTokenProvider.issueToken(principal);
        return new AuthTokenResponse(token, "Bearer", jwtTokenProvider.getExpiresInSeconds(), toProfile(user));
    }

    private void ensureDefaultInAppChannel(UserDocument user, Instant now) {
        if (notificationChannelRepository.existsByUserIdAndChannelType(user.userId(), "in_app")) {
            return;
        }
        notificationChannelRepository.save(new NotificationChannelDocument(
                null,
                "nch_" + generateHexToken(12),
                user.userId(),
                user.workspaceId(),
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

    private String buildRssUrl(String rssToken) {
        return properties.publicBaseUrl() + "/api/v1/rss/" + rssToken + ".xml";
    }

    private String generateHexToken(int numBytes) {
        byte[] bytes = new byte[numBytes];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String normalizeEmail(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String resolveDisplayName(String rawDisplayName, String normalizedEmail) {
        if (rawDisplayName != null && !rawDisplayName.isBlank()) {
            return rawDisplayName.trim();
        }
        int at = normalizedEmail.indexOf('@');
        String prefix = at > 0 ? normalizedEmail.substring(0, at) : normalizedEmail;
        return prefix.length() > 40 ? prefix.substring(0, 40) : prefix;
    }

    private static UserProfileResponse toProfile(UserDocument user) {
        return new UserProfileResponse(
                user.userId(),
                user.email(),
                user.displayName(),
                user.role(),
                user.planTier(),
                user.preferredChannels() != null ? user.preferredChannels() : List.of(),
                user.createdAt()
        );
    }
}
