package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AuthConfigResponse;
import com.pulsehub.api.api.dto.AuthMeResponse;
import com.pulsehub.api.api.dto.AuthTokenResponse;
import com.pulsehub.api.api.dto.ChangePasswordRequest;
import com.pulsehub.api.api.dto.LoginRequest;
import com.pulsehub.api.api.dto.LogoutRequest;
import com.pulsehub.api.api.dto.LogoutResponse;
import com.pulsehub.api.api.dto.QuotaItemResponse;
import com.pulsehub.api.api.dto.RegisterRequest;
import com.pulsehub.api.api.dto.ResetPasswordRequest;
import com.pulsehub.api.api.dto.ResetPasswordResponse;
import com.pulsehub.api.api.dto.RssTokenResponse;
import com.pulsehub.api.api.dto.SendEmailCodeRequest;
import com.pulsehub.api.api.dto.SendEmailCodeResponse;
import com.pulsehub.api.api.dto.UpdateProfileRequest;
import com.pulsehub.api.api.dto.UserProfileResponse;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.AuthOtpService;
import com.pulsehub.api.security.AuthSessionService;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.security.LoginLockoutService;
import com.pulsehub.api.security.PasswordHasher;
import com.pulsehub.api.security.TurnstileVerifier;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * Handles email OTP verification, registration, login, password reset/change,
 * session logout/revocation, profile updates, quota introspection, and RSS token rotation.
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
    private final AuthOtpService authOtpService;
    private final AuthSessionService authSessionService;
    private final LoginLockoutService loginLockoutService;
    private final TurnstileVerifier turnstileVerifier;
    private final MailSender mailSender;
    private final ComplianceLexiconService complianceLexiconService;
    private final EffectivePlanService effectivePlanService;
    private final SecureRandom secureRandom = new SecureRandom();

    @Autowired
    public AuthService(
            UserRepository userRepository,
            NotificationChannelRepository notificationChannelRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            PasswordHasher passwordHasher,
            JwtTokenProvider jwtTokenProvider,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties,
            AuthOtpService authOtpService,
            AuthSessionService authSessionService,
            LoginLockoutService loginLockoutService,
            TurnstileVerifier turnstileVerifier,
            MailSender mailSender,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider,
            ObjectProvider<EffectivePlanService> effectivePlanServiceProvider
    ) {
        this(
                userRepository,
                notificationChannelRepository,
                radarRuleRepository,
                deliveryLogRepository,
                passwordHasher,
                jwtTokenProvider,
                quotaService,
                rateLimiter,
                properties,
                authOtpService,
                authSessionService,
                loginLockoutService,
                turnstileVerifier,
                mailSender,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                effectivePlanServiceProvider != null ? effectivePlanServiceProvider.getIfAvailable() : null
        );
    }

    public AuthService(
            UserRepository userRepository,
            NotificationChannelRepository notificationChannelRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            PasswordHasher passwordHasher,
            JwtTokenProvider jwtTokenProvider,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties,
            AuthOtpService authOtpService,
            AuthSessionService authSessionService,
            LoginLockoutService loginLockoutService,
            TurnstileVerifier turnstileVerifier,
            MailSender mailSender
    ) {
        this(
                userRepository,
                notificationChannelRepository,
                radarRuleRepository,
                deliveryLogRepository,
                passwordHasher,
                jwtTokenProvider,
                quotaService,
                rateLimiter,
                properties,
                authOtpService,
                authSessionService,
                loginLockoutService,
                turnstileVerifier,
                mailSender,
                (ComplianceLexiconService) null,
                (EffectivePlanService) null
        );
    }

    public AuthService(
            UserRepository userRepository,
            NotificationChannelRepository notificationChannelRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            PasswordHasher passwordHasher,
            JwtTokenProvider jwtTokenProvider,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties,
            AuthOtpService authOtpService,
            AuthSessionService authSessionService,
            LoginLockoutService loginLockoutService,
            TurnstileVerifier turnstileVerifier,
            MailSender mailSender,
            ComplianceLexiconService complianceLexiconService
    ) {
        this(
                userRepository,
                notificationChannelRepository,
                radarRuleRepository,
                deliveryLogRepository,
                passwordHasher,
                jwtTokenProvider,
                quotaService,
                rateLimiter,
                properties,
                authOtpService,
                authSessionService,
                loginLockoutService,
                turnstileVerifier,
                mailSender,
                complianceLexiconService,
                null
        );
    }

    public AuthService(
            UserRepository userRepository,
            NotificationChannelRepository notificationChannelRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            PasswordHasher passwordHasher,
            JwtTokenProvider jwtTokenProvider,
            QuotaService quotaService,
            SlidingWindowRateLimiter rateLimiter,
            PulseHubProperties properties,
            AuthOtpService authOtpService,
            AuthSessionService authSessionService,
            LoginLockoutService loginLockoutService,
            TurnstileVerifier turnstileVerifier,
            MailSender mailSender,
            ComplianceLexiconService complianceLexiconService,
            EffectivePlanService effectivePlanService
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
        this.authOtpService = authOtpService;
        this.authSessionService = authSessionService;
        this.loginLockoutService = loginLockoutService;
        this.turnstileVerifier = turnstileVerifier;
        this.mailSender = mailSender;
        this.complianceLexiconService = complianceLexiconService;
        this.effectivePlanService = effectivePlanService;
    }

    public AuthConfigResponse getAuthConfig() {
        boolean turnstileEnabled = turnstileVerifier.isEnabled();
        return new AuthConfigResponse(
                turnstileEnabled,
                turnstileEnabled ? turnstileVerifier.siteKey() : "",
                isDevCodePreviewActive(),
                properties.auth().otpCooldownSeconds(),
                properties.auth().otpTtlSeconds()
        );
    }

    public SendEmailCodeResponse sendEmailCode(SendEmailCodeRequest request, String clientIp) {
        String purpose = authOtpService.normalizePurpose(request.purpose());
        String email = normalizeEmail(request.email());

        rateLimiter.checkAllowed(RateLimitPolicies.AUTH_OTP_SEND_IP, clientIp);
        rateLimiter.checkAllowed(RateLimitPolicies.AUTH_OTP_SEND_EMAIL, purpose + ":" + email);
        turnstileVerifier.verify(request.turnstileToken(), clientIp);

        if (AuthOtpService.PURPOSE_REGISTER.equals(purpose)) {
            if (userRepository.findByEmail(email).isPresent()) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "email already registered");
            }
        } else if (AuthOtpService.PURPOSE_RESET_PASSWORD.equals(purpose)) {
            if (userRepository.findByEmail(email).filter(u -> "active".equals(u.status())).isEmpty()) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "account not found for this email");
            }
        }

        AuthOtpService.IssuedOtp issued = authOtpService.issueCode(purpose, email);

        boolean isRegister = AuthOtpService.PURPOSE_REGISTER.equals(purpose);
        String subject = isRegister
                ? "【PulseHub 脉络智汇】注册验证码"
                : "【PulseHub 脉络智汇】重置密码验证码";
        int ttlMinutes = Math.max(1, issued.expiresInSeconds() / 60);
        String actionPrompt = isRegister
                ? "您正在注册 PulseHub 脉络智汇账号，本次邮箱验证码为："
                : "您正在重置 PulseHub 脉络智汇登录密码，本次验证码为：";
        String body = "您好，\n\n" + actionPrompt + issued.code()
                + "\n有效期 " + ttlMinutes + " 分钟，请勿向他人泄露。\n\n如非本人操作，请忽略此邮件。";

        MailSender.MailSendResult mailResult;
        try {
            mailResult = mailSender.send(new MailSender.MailMessage(email, subject, body));
        } catch (RuntimeException ex) {
            authOtpService.clearIssuedCode(purpose, email);
            throw ex;
        }
        if (!mailResult.delivered()) {
            authOtpService.clearIssuedCode(purpose, email);
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "failed to deliver verification email");
        }

        String deliveryMode = isSmtpConfigured() ? "smtp" : "dev_log";
        String devPreviewCode = isDevCodePreviewActive() ? issued.code() : null;
        return new SendEmailCodeResponse(
                true,
                purpose,
                issued.cooldownSeconds(),
                issued.expiresInSeconds(),
                deliveryMode,
                devPreviewCode
        );
    }

    public AuthTokenResponse register(RegisterRequest request, String clientIp) {
        rateLimiter.checkAllowed(RateLimitPolicies.AUTH_REGISTER, clientIp);
        turnstileVerifier.verify(request.turnstileToken(), clientIp);
        validatePasswordComplexity(request.password());

        String email = normalizeEmail(request.email());
        String displayName = resolveDisplayName(request.displayName(), email);
        assertDisplayNameAllowed(displayName);
        if (userRepository.findByEmail(email).isPresent()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "email already registered");
        }

        authOtpService.verifyAndConsume(AuthOtpService.PURPOSE_REGISTER, email, request.emailCode());

        Instant now = Instant.now();
        String userId = "usr_" + generateHexToken(12);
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
                UserDocument.CURRENT_SCHEMA_VERSION,
                Boolean.TRUE,
                1L,
                now
        );

        UserDocument saved;
        try {
            saved = userRepository.save(user);
        } catch (DuplicateKeyException ex) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "email already registered");
        }

        ensureDefaultInAppChannel(saved, now);
        authSessionService.cacheTokenVersion(saved.userId(), saved.effectiveTokenVersion());
        return issueTokenResponse(saved);
    }

    public AuthTokenResponse login(LoginRequest request, String clientIp) {
        String email = normalizeEmail(request.email());
        loginLockoutService.checkNotLocked(email);
        rateLimiter.checkAllowed(RateLimitPolicies.AUTH_LOGIN, clientIp + ":" + email);
        turnstileVerifier.verify(request.turnstileToken(), clientIp);

        UserDocument user = userRepository.findByEmail(email)
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> {
                    loginLockoutService.recordFailure(email);
                    return new PulseHubException(ErrorCode.UNAUTHORIZED, "invalid email or password");
                });

        if (!passwordHasher.verify(request.password(), user.passwordHash())) {
            loginLockoutService.recordFailure(email);
            throw new PulseHubException(ErrorCode.UNAUTHORIZED, "invalid email or password");
        }
        loginLockoutService.clearFailures(email);
        return issueTokenResponse(user);
    }

    public ResetPasswordResponse resetPassword(ResetPasswordRequest request, String clientIp) {
        String email = normalizeEmail(request.email());
        rateLimiter.checkAllowed(RateLimitPolicies.AUTH_PASSWORD_RESET, clientIp + ":" + email);
        turnstileVerifier.verify(request.turnstileToken(), clientIp);
        validatePasswordComplexity(request.newPassword());

        UserDocument existing = userRepository.findByEmail(email)
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.BAD_REQUEST, "account not found for this email"));

        authOtpService.verifyAndConsume(AuthOtpService.PURPOSE_RESET_PASSWORD, email, request.emailCode());

        Instant now = Instant.now();
        long nextVersion = existing.effectiveTokenVersion() + 1L;
        UserDocument updated = existing.withPassword(passwordHasher.hash(request.newPassword()), nextVersion, true, now);
        userRepository.save(updated);
        authSessionService.cacheTokenVersion(existing.userId(), nextVersion);
        loginLockoutService.clearFailures(email);
        return new ResetPasswordResponse(true);
    }

    public AuthTokenResponse changePassword(AuthenticatedUser principal, ChangePasswordRequest request) {
        rateLimiter.checkAllowed(RateLimitPolicies.AUTH_PASSWORD_CHANGE, principal.userId());
        validatePasswordComplexity(request.newPassword());

        UserDocument existing = userRepository.findByUserId(principal.userId())
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "account unavailable"));

        if (!passwordHasher.verify(request.currentPassword(), existing.passwordHash())) {
            // Must return 400 / 40001 (never 40101) so frontend API client does not clear active session.
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "current password is incorrect");
        }
        if (request.newPassword().equals(request.currentPassword())) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "new password must differ from current password");
        }

        Instant now = Instant.now();
        long nextVersion = existing.effectiveTokenVersion() + 1L;
        UserDocument updated = existing.withPassword(
                passwordHasher.hash(request.newPassword()), nextVersion, existing.effectiveEmailVerified(), now);
        UserDocument saved = userRepository.save(updated);
        authSessionService.cacheTokenVersion(saved.userId(), nextVersion);
        loginLockoutService.clearFailures(existing.email());
        return issueTokenResponse(saved);
    }

    public LogoutResponse logout(AuthenticatedUser principal, LogoutRequest request) {
        boolean allDevices = request != null && request.isAllDevices();
        if (allDevices) {
            authSessionService.bumpTokenVersion(principal.userId());
        } else {
            authSessionService.revokeToken(principal);
        }
        return new LogoutResponse(true, allDevices);
    }

    public UserProfileResponse updateProfile(AuthenticatedUser principal, UpdateProfileRequest request) {
        rateLimiter.checkAllowed(RateLimitPolicies.AUTH_PROFILE_UPDATE, principal.userId());

        String trimmed = request.displayName() == null ? "" : request.displayName().trim();
        if (trimmed.isEmpty() || trimmed.length() > 40) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "display_name must be between 1 and 40 characters");
        }
        assertDisplayNameAllowed(trimmed);

        UserDocument existing = userRepository.findByUserId(principal.userId())
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "account unavailable"));

        UserDocument updated = existing.withDisplayName(trimmed, Instant.now());
        UserDocument saved = userRepository.save(updated);
        return toProfile(saved);
    }

    public AuthMeResponse getCurrentUser(AuthenticatedUser principal) {
        UserDocument user = userRepository.findByUserId(principal.userId())
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "account unavailable"));

        EffectivePlanService.EffectivePlan effectivePlan = resolveEffectivePlan(user);
        List<QuotaItemResponse> quotas = quotaService.getTodayQuotas(user.userId(), effectivePlan.planTier());
        long unreadCount = deliveryLogRepository.countByUserIdAndChannelTypeAndReadAtIsNull(user.userId(), "in_app");
        long radarCount = radarRuleRepository.countByUserId(user.userId());
        int radarLimit = quotaService.getRadarLimit(effectivePlan.planTier());
        String rssUrl = buildRssUrl(user.rssToken());

        return new AuthMeResponse(toProfile(user, effectivePlan), quotas, unreadCount, radarCount, radarLimit, rssUrl);
    }

    public RssTokenResponse rotateRssToken(String userId) {
        rateLimiter.checkAllowed(RateLimitPolicies.RSS_ROTATE, userId);

        UserDocument existing = userRepository.findByUserId(userId)
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "account unavailable"));

        String newToken = generateHexToken(32);
        UserDocument updated = existing.withRssToken(newToken, Instant.now());
        userRepository.save(updated);
        return new RssTokenResponse(newToken, buildRssUrl(newToken));
    }

    public boolean isDevCodePreviewActive() {
        boolean isDevEnv = "dev".equalsIgnoreCase(properties.env());
        boolean smtpUnconfigured = !isSmtpConfigured();
        boolean previewFlagEnabled = properties.auth() != null && properties.auth().devCodePreview();
        return isDevEnv && smtpUnconfigured && previewFlagEnabled;
    }

    private boolean isSmtpConfigured() {
        return properties.smtp() != null
                && properties.smtp().host() != null
                && !properties.smtp().host().isBlank();
    }

    private AuthTokenResponse issueTokenResponse(UserDocument user) {
        EffectivePlanService.EffectivePlan effectivePlan = resolveEffectivePlan(user);
        AuthenticatedUser principal = new AuthenticatedUser(
                user.userId(),
                user.email(),
                user.role(),
                effectivePlan.planTier(),
                user.effectiveTokenVersion()
        );
        String token = jwtTokenProvider.issueToken(principal);
        return new AuthTokenResponse(token, "Bearer", jwtTokenProvider.getExpiresInSeconds(), toProfile(user, effectivePlan));
    }

    private void ensureDefaultInAppChannel(UserDocument user, Instant now) {
        com.pulsehub.api.notification.NotificationChannelService.ensureDefaultInAppChannel(
                notificationChannelRepository, user, now);
    }

    private String buildRssUrl(String rssToken) {
        return properties.publicBaseUrl() + "/api/v1/rss/" + rssToken + ".xml";
    }

    private String generateHexToken(int numBytes) {
        return com.pulsehub.api.notification.NotificationChannelService.generateHexToken(numBytes);
    }

    private static void validatePasswordComplexity(String password) {
        if (password == null || password.length() < 8 || password.length() > 72) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "password must be 8-72 characters and include at least one letter and one digit"
            );
        }
        boolean hasLetter = false;
        boolean hasDigit = false;
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) {
                hasLetter = true;
            } else if (c >= '0' && c <= '9') {
                hasDigit = true;
            }
            if (hasLetter && hasDigit) {
                return;
            }
        }
        throw new PulseHubException(
                ErrorCode.BAD_REQUEST,
                "password must be 8-72 characters and include at least one letter and one digit"
        );
    }

    private void assertDisplayNameAllowed(String displayName) {
        if (displayName == null || displayName.isBlank()) {
            return;
        }
        if (complianceLexiconService != null) {
            complianceLexiconService.assertTextAllowed(displayName, "昵称");
        } else if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(displayName)) {
            throw new PulseHubException(
                    ErrorCode.CONTENT_MODERATION_BLOCKED,
                    "输入内容「昵称」包含受限或违规词汇，请修改后重试"
            );
        }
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

    private EffectivePlanService.EffectivePlan resolveEffectivePlan(UserDocument user) {
        if (effectivePlanService != null) {
            return effectivePlanService.resolveFromUser(user);
        }
        return EffectivePlanService.EffectivePlan.of(user.planTier(), user.planExpiresAt());
    }

    private UserProfileResponse toProfile(UserDocument user) {
        return toProfile(user, resolveEffectivePlan(user));
    }

    private static UserProfileResponse toProfile(UserDocument user, EffectivePlanService.EffectivePlan effectivePlan) {
        return new UserProfileResponse(
                user.userId(),
                user.email(),
                user.displayName(),
                user.role(),
                effectivePlan.planTier(),
                user.preferredChannels() != null ? user.preferredChannels() : List.of(),
                user.effectiveEmailVerified(),
                user.createdAt(),
                effectivePlan.planExpiresAt()
        );
    }
}
