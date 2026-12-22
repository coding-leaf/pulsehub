package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.AuthConfigResponse;
import com.pulsehub.api.api.dto.AuthTokenResponse;
import com.pulsehub.api.api.dto.ChangePasswordRequest;
import com.pulsehub.api.api.dto.LoginRequest;
import com.pulsehub.api.api.dto.LogoutRequest;
import com.pulsehub.api.api.dto.LogoutResponse;
import com.pulsehub.api.api.dto.RegisterRequest;
import com.pulsehub.api.api.dto.ResetPasswordRequest;
import com.pulsehub.api.api.dto.ResetPasswordResponse;
import com.pulsehub.api.api.dto.SendEmailCodeRequest;
import com.pulsehub.api.api.dto.SendEmailCodeResponse;
import com.pulsehub.api.api.dto.UpdateProfileRequest;
import com.pulsehub.api.api.dto.UserProfileResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.notification.DevLogMailSender;
import com.pulsehub.api.notification.MailSender;
import com.pulsehub.api.quota.QuotaService;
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
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class AuthServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final PasswordHasher passwordHasher = new PasswordHasher();

    private UserRepository userRepository;
    private NotificationChannelRepository channelRepository;
    private RadarRuleRepository radarRepository;
    private DeliveryLogRepository deliveryLogRepository;
    private QuotaService quotaService;
    private SlidingWindowRateLimiter rateLimiter;
    private StringRedisTemplate redisTemplate;
    private Map<String, UserDocument> usersByEmail;
    private Map<String, UserDocument> usersById;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        channelRepository = mock(NotificationChannelRepository.class);
        radarRepository = mock(RadarRuleRepository.class);
        deliveryLogRepository = mock(DeliveryLogRepository.class);
        quotaService = mock(QuotaService.class);
        rateLimiter = mock(SlidingWindowRateLimiter.class);
        redisTemplate = mock(StringRedisTemplate.class);
        usersByEmail = new ConcurrentHashMap<>();
        usersById = new ConcurrentHashMap<>();

        when(userRepository.findByEmail(any())).thenAnswer(inv -> {
            String email = inv.getArgument(0);
            return Optional.ofNullable(usersByEmail.get(email));
        });
        when(userRepository.findByUserId(any())).thenAnswer(inv -> {
            String userId = inv.getArgument(0);
            return Optional.ofNullable(usersById.get(userId));
        });
        when(userRepository.save(any(UserDocument.class))).thenAnswer(inv -> {
            UserDocument doc = inv.getArgument(0);
            usersByEmail.put(doc.email(), doc);
            usersById.put(doc.userId(), doc);
            return doc;
        });
        when(channelRepository.existsByUserIdAndChannelType(any(), any())).thenReturn(false);
    }

    private PulseHubProperties buildProperties(
            String env,
            String smtpHost,
            boolean devCodePreview,
            String turnstileSiteKey,
            String turnstileSecretKey
    ) {
        return new PulseHubProperties(
                "0.1.0",
                env,
                "mongodb+redis+qdrant",
                "http://127.0.0.1:8080",
                "http://127.0.0.1:5173",
                List.of("http://127.0.0.1:5173"),
                new PulseHubProperties.SecurityProperties(
                        "unit-test-jwt-secret-32-bytes-minimum-key",
                        86400L,
                        "",
                        "",
                        ""
                ),
                null,
                null,
                new PulseHubProperties.SmtpProperties(smtpHost, 587, "", "", "noreply@pulsehub.local"),
                new PulseHubProperties.AuthProperties(
                        600,
                        60,
                        5,
                        devCodePreview,
                        turnstileSiteKey,
                        turnstileSecretKey
                )
        );
    }

    private AuthHarness createHarness(PulseHubProperties props, MailSender mailSender, TurnstileVerifier turnstile) {
        JwtTokenProvider jwtProvider = new JwtTokenProvider(props, objectMapper);
        AuthOtpService otpService = new AuthOtpService(redisTemplate, objectMapper, props);
        AuthSessionService sessionService = new AuthSessionService(userRepository, redisTemplate);
        LoginLockoutService loginLockoutService = new LoginLockoutService(redisTemplate);
        AuthService authService = new AuthService(
                userRepository,
                channelRepository,
                radarRepository,
                deliveryLogRepository,
                passwordHasher,
                jwtProvider,
                quotaService,
                rateLimiter,
                props,
                otpService,
                sessionService,
                loginLockoutService,
                turnstile,
                mailSender
        );
        return new AuthHarness(authService, jwtProvider, otpService, sessionService, loginLockoutService);
    }

    @Test
    void devPreviewCodeGateEnforcesAllThreeConditionsStrictly() {
        // 1) dev + blank SMTP + devCodePreview=true => exposes 6-digit preview code
        PulseHubProperties devProps = buildProperties("dev", "", true, "", "");
        AuthHarness devHarness = createHarness(devProps, new DevLogMailSender(), new TurnstileVerifier(devProps, objectMapper));
        AuthConfigResponse devConfig = devHarness.authService().getAuthConfig();
        assertThat(devConfig.devCodePreviewEnabled()).isTrue();
        assertThat(devConfig.turnstileEnabled()).isFalse();

        SendEmailCodeResponse devResp = devHarness.authService().sendEmailCode(
                new SendEmailCodeRequest("devuser@example.com", "register", null), "127.0.0.1"
        );
        assertThat(devResp.sent()).isTrue();
        assertThat(devResp.deliveryMode()).isEqualTo("dev_log");
        assertThat(devResp.devPreviewCode()).matches("\\d{6}");

        // 2) prod + blank SMTP + devCodePreview=true => strictly null
        PulseHubProperties prodProps = buildProperties("prod", "", true, "", "");
        AuthHarness prodHarness = createHarness(prodProps, new DevLogMailSender(), new TurnstileVerifier(prodProps, objectMapper));
        assertThat(prodHarness.authService().getAuthConfig().devCodePreviewEnabled()).isFalse();
        SendEmailCodeResponse prodResp = prodHarness.authService().sendEmailCode(
                new SendEmailCodeRequest("produser@example.com", "register", null), "127.0.0.1"
        );
        assertThat(prodResp.devPreviewCode()).isNull();

        // 3) dev + SMTP configured + devCodePreview=true => strictly null
        PulseHubProperties smtpProps = buildProperties("dev", "smtp.example.com", true, "", "");
        MailSender okMail = msg -> new MailSender.MailSendResult(true, "sent");
        AuthHarness smtpHarness = createHarness(smtpProps, okMail, new TurnstileVerifier(smtpProps, objectMapper));
        assertThat(smtpHarness.authService().getAuthConfig().devCodePreviewEnabled()).isFalse();
        SendEmailCodeResponse smtpResp = smtpHarness.authService().sendEmailCode(
                new SendEmailCodeRequest("smtpuser@example.com", "register", null), "127.0.0.1"
        );
        assertThat(smtpResp.deliveryMode()).isEqualTo("smtp");
        assertThat(smtpResp.devPreviewCode()).isNull();

        // 4) dev + blank SMTP + devCodePreview=false => strictly null
        PulseHubProperties flagOffProps = buildProperties("dev", "", false, "", "");
        AuthHarness flagOffHarness = createHarness(flagOffProps, new DevLogMailSender(), new TurnstileVerifier(flagOffProps, objectMapper));
        SendEmailCodeResponse flagOffResp = flagOffHarness.authService().sendEmailCode(
                new SendEmailCodeRequest("flagoff@example.com", "register", null), "127.0.0.1"
        );
        assertThat(flagOffResp.devPreviewCode()).isNull();
    }

    @Test
    void otpEnforcesCooldownFiveAttemptLockoutAndSingleUse() {
        PulseHubProperties props = buildProperties("dev", "", true, "", "");
        AuthHarness harness = createHarness(props, new DevLogMailSender(), new TurnstileVerifier(props, objectMapper));

        SendEmailCodeResponse first = harness.authService().sendEmailCode(
                new SendEmailCodeRequest("alice@example.com", "register", null), "10.0.0.1"
        );
        String code = first.devPreviewCode();
        assertThat(code).matches("\\d{6}");

        // Immediate resend blocked by 60s cooldown (42901)
        assertThatThrownBy(() -> harness.authService().sendEmailCode(
                new SendEmailCodeRequest("alice@example.com", "register", null), "10.0.0.1"
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.RATE_LIMITED);

        // 5 consecutive wrong codes invalidate the OTP
        String wrongCode = "000000".equals(code) ? "999999" : "000000";
        for (int attempt = 1; attempt <= 5; attempt++) {
            assertThatThrownBy(() -> harness.otpService().verifyAndConsume("register", "alice@example.com", wrongCode))
                    .isInstanceOf(PulseHubException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);
        }

        // 6th attempt with the CORRECT code fails because OTP was invalidated on 5th failure
        assertThatThrownBy(() -> harness.otpService().verifyAndConsume("register", "alice@example.com", code))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Single-use consumption on fresh email
        SendEmailCodeResponse second = harness.authService().sendEmailCode(
                new SendEmailCodeRequest("bob@example.com", "register", null), "10.0.0.1"
        );
        harness.otpService().verifyAndConsume("register", "bob@example.com", second.devPreviewCode());
        assertThatThrownBy(() -> harness.otpService().verifyAndConsume("register", "bob@example.com", second.devPreviewCode()))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void failedMailDeliveryRollsBackOtpAndCooldown() {
        PulseHubProperties props = buildProperties("dev", "", true, "", "");
        java.util.concurrent.atomic.AtomicBoolean shouldSucceed = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.atomic.AtomicReference<String> failedBody = new java.util.concurrent.atomic.AtomicReference<>();
        MailSender flakyMail = message -> {
            if (!shouldSucceed.get()) {
                failedBody.set(message.textBody());
                return new MailSender.MailSendResult(false, "smtp connection refused");
            }
            return new MailSender.MailSendResult(true, "delivered");
        };
        AuthHarness harness = createHarness(props, flakyMail, new TurnstileVerifier(props, objectMapper));

        // 1) Mail failure throws 50301 and clears both OTP & cooldown
        assertThatThrownBy(() -> harness.authService().sendEmailCode(
                new SendEmailCodeRequest("retry@example.com", "register", null), "10.0.0.2"
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DEPENDENCY_UNAVAILABLE);

        // Extract the undelivered 6-digit code from the failed message body and confirm it is NOT valid
        String undeliveredCode = failedBody.get().replaceAll("(?s).*?(\\d{6}).*", "$1");
        assertThat(undeliveredCode).matches("\\d{6}");
        assertThatThrownBy(() -> harness.otpService().verifyAndConsume("register", "retry@example.com", undeliveredCode))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // 2) Immediate retry succeeds without hitting 60s cooldown once mail recovers
        shouldSucceed.set(true);
        SendEmailCodeResponse retried = harness.authService().sendEmailCode(
                new SendEmailCodeRequest("retry@example.com", "register", null), "10.0.0.2"
        );
        assertThat(retried.sent()).isTrue();
        assertThat(retried.devPreviewCode()).matches("\\d{6}");
        harness.otpService().verifyAndConsume("register", "retry@example.com", retried.devPreviewCode());
    }

    @Test
    void registerRequiresValidOtpAndSetsEmailVerifiedAndTokenVersion() {
        PulseHubProperties props = buildProperties("dev", "", true, "", "");
        AuthHarness harness = createHarness(props, new DevLogMailSender(), new TurnstileVerifier(props, objectMapper));

        // Fails without OTP issued
        assertThatThrownBy(() -> harness.authService().register(
                new RegisterRequest("newuser@example.com", "StrongPass#2026", "New User", "123456", null),
                "127.0.0.1"
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        SendEmailCodeResponse sent = harness.authService().sendEmailCode(
                new SendEmailCodeRequest("newuser@example.com", "register", null), "127.0.0.1"
        );
        AuthTokenResponse registered = harness.authService().register(
                new RegisterRequest("newuser@example.com", "StrongPass#2026", "New User", sent.devPreviewCode(), null),
                "127.0.0.1"
        );

        assertThat(registered.user().emailVerified()).isTrue();
        assertThat(registered.user().displayName()).isEqualTo("New User");
        AuthenticatedUser decoded = harness.jwtProvider().verifyToken(registered.accessToken());
        assertThat(decoded.tokenVersion()).isEqualTo(1L);
        assertThat(decoded.tokenId()).isNotBlank();
        assertThat(harness.sessionService().isSessionValid(decoded)).isTrue();
    }

    @Test
    void resetPasswordVerifiesOtpUpdatesHashAndBumpsTokenVersion() {
        PulseHubProperties props = buildProperties("dev", "", true, "", "");
        AuthHarness harness = createHarness(props, new DevLogMailSender(), new TurnstileVerifier(props, objectMapper));

        UserDocument existing = seedUser("usr_reset", "reset@example.com", "OldPass#2026", 1L);
        AuthTokenResponse loginBefore = harness.authService().login(
                new LoginRequest(existing.email(), "OldPass#2026", null), "127.0.0.1"
        );
        AuthenticatedUser oldPrincipal = harness.jwtProvider().verifyToken(loginBefore.accessToken());
        assertThat(harness.sessionService().isSessionValid(oldPrincipal)).isTrue();

        SendEmailCodeResponse resetCode = harness.authService().sendEmailCode(
                new SendEmailCodeRequest(existing.email(), "reset_password", null), "127.0.0.1"
        );
        ResetPasswordResponse resetResp = harness.authService().resetPassword(
                new ResetPasswordRequest(existing.email(), resetCode.devPreviewCode(), "NewPass#2026", null),
                "127.0.0.1"
        );

        assertThat(resetResp.reset()).isTrue();
        UserDocument updated = usersById.get("usr_reset");
        assertThat(updated.effectiveTokenVersion()).isEqualTo(2L);
        assertThat(updated.passwordUpdatedAt()).isNotNull();
        assertThat(passwordHasher.verify("NewPass#2026", updated.passwordHash())).isTrue();
        assertThat(harness.sessionService().isSessionValid(oldPrincipal)).isFalse();

        // Login with new password succeeds with tv=2
        AuthTokenResponse loginAfter = harness.authService().login(
                new LoginRequest(existing.email(), "NewPass#2026", null), "127.0.0.1"
        );
        AuthenticatedUser newPrincipal = harness.jwtProvider().verifyToken(loginAfter.accessToken());
        assertThat(newPrincipal.tokenVersion()).isEqualTo(2L);
        assertThat(harness.sessionService().isSessionValid(newPrincipal)).isTrue();
    }

    @Test
    void changePasswordReturns40001OnWrongCurrentPasswordAndIssuesFreshTokenOnSuccess() {
        PulseHubProperties props = buildProperties("dev", "", true, "", "");
        AuthHarness harness = createHarness(props, new DevLogMailSender(), new TurnstileVerifier(props, objectMapper));

        seedUser("usr_chg", "change@example.com", "CurrentPass#1", 1L);
        AuthTokenResponse initial = harness.authService().login(
                new LoginRequest("change@example.com", "CurrentPass#1", null), "127.0.0.1"
        );
        AuthenticatedUser oldPrincipal = harness.jwtProvider().verifyToken(initial.accessToken());

        // Wrong current password MUST return 40001 (never 40101)
        assertThatThrownBy(() -> harness.authService().changePassword(
                oldPrincipal,
                new ChangePasswordRequest("WrongPass#999", "BrandNewPass#2")
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);
        assertThat(harness.sessionService().isSessionValid(oldPrincipal)).isTrue();

        // Identical new password rejected with 40001
        assertThatThrownBy(() -> harness.authService().changePassword(
                oldPrincipal,
                new ChangePasswordRequest("CurrentPass#1", "CurrentPass#1")
        ))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Valid change bumps token_version, returns fresh token, and invalidates old token
        AuthTokenResponse rotated = harness.authService().changePassword(
                oldPrincipal,
                new ChangePasswordRequest("CurrentPass#1", "BrandNewPass#2")
        );
        AuthenticatedUser newPrincipal = harness.jwtProvider().verifyToken(rotated.accessToken());
        assertThat(newPrincipal.tokenVersion()).isEqualTo(2L);
        assertThat(harness.sessionService().isSessionValid(newPrincipal)).isTrue();
        assertThat(harness.sessionService().isSessionValid(oldPrincipal)).isFalse();
    }

    @Test
    void logoutSingleRevokesOnlyCurrentJtiWhileAllDevicesBumpsTokenVersion() {
        PulseHubProperties props = buildProperties("dev", "", true, "", "");
        AuthHarness harness = createHarness(props, new DevLogMailSender(), new TurnstileVerifier(props, objectMapper));

        seedUser("usr_out", "logout@example.com", "LogoutPass#1", 1L);
        String tokenA = harness.authService().login(
                new LoginRequest("logout@example.com", "LogoutPass#1", null), "127.0.0.1"
        ).accessToken();
        String tokenB = harness.authService().login(
                new LoginRequest("logout@example.com", "LogoutPass#1", null), "127.0.0.2"
        ).accessToken();

        AuthenticatedUser principalA = harness.jwtProvider().verifyToken(tokenA);
        AuthenticatedUser principalB = harness.jwtProvider().verifyToken(tokenB);
        assertThat(principalA.tokenId()).isNotEqualTo(principalB.tokenId());

        // Single-device logout revokes only tokenA
        LogoutResponse singleResp = harness.authService().logout(principalA, new LogoutRequest(false));
        assertThat(singleResp.loggedOut()).isTrue();
        assertThat(singleResp.allDevices()).isFalse();
        assertThat(harness.sessionService().isSessionValid(principalA)).isFalse();
        assertThat(harness.sessionService().isSessionValid(principalB)).isTrue();

        // All-device logout bumps token_version and invalidates tokenB too
        LogoutResponse allResp = harness.authService().logout(principalB, new LogoutRequest(true));
        assertThat(allResp.loggedOut()).isTrue();
        assertThat(allResp.allDevices()).isTrue();
        assertThat(harness.sessionService().isSessionValid(principalB)).isFalse();
        assertThat(usersById.get("usr_out").effectiveTokenVersion()).isEqualTo(2L);
    }

    @Test
    void updateProfileUpdatesDisplayNameAndPreservesTokenVersionAndEmailVerified() {
        PulseHubProperties props = buildProperties("dev", "", true, "", "");
        AuthHarness harness = createHarness(props, new DevLogMailSender(), new TurnstileVerifier(props, objectMapper));

        seedUser("usr_prof", "profile@example.com", "ProfilePass#1", 3L);
        AuthenticatedUser principal = new AuthenticatedUser("usr_prof", "profile@example.com", "user", "beta_free", 3L);

        UserProfileResponse updated = harness.authService().updateProfile(
                principal, new UpdateProfileRequest("  Pulse Analyst  ")
        );
        assertThat(updated.displayName()).isEqualTo("Pulse Analyst");
        assertThat(updated.emailVerified()).isTrue();
        assertThat(usersById.get("usr_prof").effectiveTokenVersion()).isEqualTo(3L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void turnstileVerifierBypassesWhenDisabledAndEnforcesSiteverifyWhenEnabled() throws Exception {
        // Disabled when secret key is blank
        PulseHubProperties disabledProps = buildProperties("dev", "", true, "", "");
        TurnstileVerifier disabledVerifier = new TurnstileVerifier(disabledProps, objectMapper);
        assertThat(disabledVerifier.isEnabled()).isFalse();
        disabledVerifier.verify(null, "127.0.0.1");

        // Enabled with mocked HttpClient (100% offline)
        PulseHubProperties enabledProps = buildProperties("prod", "", false, "site-key-123", "secret-key-xyz");
        HttpClient mockHttp = mock(HttpClient.class);
        HttpResponse<String> okResp = mock(HttpResponse.class);
        when(okResp.statusCode()).thenReturn(200);
        when(okResp.body()).thenReturn("{\"success\":true}");
        HttpResponse<String> failResp = mock(HttpResponse.class);
        when(failResp.statusCode()).thenReturn(200);
        when(failResp.body()).thenReturn("{\"success\":false,\"error-codes\":[\"invalid-input-response\"]}");

        TurnstileVerifier enabledVerifier = new TurnstileVerifier(
                enabledProps, objectMapper, mockHttp, URI.create("https://challenges.cloudflare.com/turnstile/v0/siteverify")
        );
        assertThat(enabledVerifier.isEnabled()).isTrue();
        assertThat(enabledVerifier.siteKey()).isEqualTo("site-key-123");

        // Missing token => 40001
        assertThatThrownBy(() -> enabledVerifier.verify("", "127.0.0.1"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Rejected token => 40001
        when(mockHttp.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(failResp);
        assertThatThrownBy(() -> enabledVerifier.verify("bad-token", "127.0.0.1"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Accepted token => passes
        when(mockHttp.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(okResp);
        enabledVerifier.verify("good-token", "127.0.0.1");
        verify(mockHttp, org.mockito.Mockito.times(2)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void loginLocksAccountAfterFiveFailuresAndClearsOnSuccessOrReset() {
        PulseHubProperties props = buildProperties("dev", "", true, "", "");
        AuthHarness harness = createHarness(props, new DevLogMailSender(), new TurnstileVerifier(props, objectMapper));

        seedUser("usr_lock", "lock@example.com", "ValidPass2026", 1L);

        // 4 failed logins followed by a successful login resets the failure streak
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> harness.authService().login(
                    new LoginRequest("lock@example.com", "WrongPass2026", null), "127.0.0.1"
            ))
                    .isInstanceOf(PulseHubException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.UNAUTHORIZED);
        }
        AuthTokenResponse okBeforeLock = harness.authService().login(
                new LoginRequest("LOCK@example.com", "ValidPass2026", null), "127.0.0.1"
        );
        assertThat(okBeforeLock.accessToken()).isNotBlank();
        assertThat(harness.loginLockoutService().isLocked("lock@example.com")).isFalse();

        // 5 consecutive wrong passwords trigger 15-minute lockout
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> harness.authService().login(
                    new LoginRequest("lock@example.com", "BadPass999", null), "127.0.0.1"
            ))
                    .isInstanceOf(PulseHubException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.UNAUTHORIZED);
        }
        assertThat(harness.loginLockoutService().isLocked("lock@example.com")).isTrue();

        // Subsequent attempt even with the CORRECT password is rejected with 429 / 42901
        assertThatThrownBy(() -> harness.authService().login(
                new LoginRequest("lock@example.com", "ValidPass2026", null), "127.0.0.1"
        ))
                .isInstanceOf(PulseHubException.class)
                .satisfies(ex -> {
                    PulseHubException phe = (PulseHubException) ex;
                    assertThat(phe.getErrorCode()).isEqualTo(ErrorCode.RATE_LIMITED);
                    assertThat(phe.getMessage()).contains("temporarily locked");
                });

        // Password reset clears lockout so user can log in immediately with the new password
        SendEmailCodeResponse resetOtp = harness.authService().sendEmailCode(
                new SendEmailCodeRequest("lock@example.com", "reset_password", null), "127.0.0.1"
        );
        harness.authService().resetPassword(
                new ResetPasswordRequest("lock@example.com", resetOtp.devPreviewCode(), "RecoveredPass99", null),
                "127.0.0.1"
        );
        assertThat(harness.loginLockoutService().isLocked("lock@example.com")).isFalse();

        AuthTokenResponse loginAfterReset = harness.authService().login(
                new LoginRequest("lock@example.com", "RecoveredPass99", null), "127.0.0.1"
        );
        assertThat(loginAfterReset.accessToken()).isNotBlank();
    }

    @Test
    void passwordComplexityRejectsLetterOnlyAndDigitOnlyPasswords() {
        PulseHubProperties props = buildProperties("dev", "", true, "", "");
        AuthHarness harness = createHarness(props, new DevLogMailSender(), new TurnstileVerifier(props, objectMapper));

        for (String weakPassword : List.of("onlyletters", "12345678", "short1", "!!!!!!!!")) {
            assertThatThrownBy(() -> harness.authService().register(
                    new RegisterRequest("weak@example.com", weakPassword, "Weak", "123456", null),
                    "127.0.0.1"
            ))
                    .isInstanceOf(PulseHubException.class)
                    .satisfies(ex -> {
                        PulseHubException phe = (PulseHubException) ex;
                        assertThat(phe.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                        assertThat(phe.getMessage()).contains("letter").contains("digit");
                    });

            assertThatThrownBy(() -> harness.authService().resetPassword(
                    new ResetPasswordRequest("weak@example.com", "123456", weakPassword, null),
                    "127.0.0.1"
            ))
                    .isInstanceOf(PulseHubException.class)
                    .satisfies(ex -> {
                        PulseHubException phe = (PulseHubException) ex;
                        assertThat(phe.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                        assertThat(phe.getMessage()).contains("letter").contains("digit");
                    });

            AuthenticatedUser principal = new AuthenticatedUser("usr_w", "weak@example.com", "user", "beta_free", 1L);
            assertThatThrownBy(() -> harness.authService().changePassword(
                    principal,
                    new ChangePasswordRequest("CurrentPass1!", weakPassword)
            ))
                    .isInstanceOf(PulseHubException.class)
                    .satisfies(ex -> {
                        PulseHubException phe = (PulseHubException) ex;
                        assertThat(phe.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                        assertThat(phe.getMessage()).contains("letter").contains("digit");
                    });
        }
    }

    private UserDocument seedUser(String userId, String email, String rawPassword, long tokenVersion) {
        Instant now = Instant.now();
        UserDocument doc = new UserDocument(
                "mongo_" + userId,
                userId,
                userId,
                email,
                "Seed User",
                passwordHasher.hash(rawPassword),
                "user",
                "beta_free",
                List.of(),
                "rss_token_" + userId,
                "active",
                now,
                now,
                "0.7",
                Boolean.TRUE,
                tokenVersion,
                now
        );
        usersByEmail.put(email, doc);
        usersById.put(userId, doc);
        return doc;
    }

    private record AuthHarness(
            AuthService authService,
            JwtTokenProvider jwtProvider,
            AuthOtpService otpService,
            AuthSessionService sessionService,
            LoginLockoutService loginLockoutService
    ) {
    }
}
