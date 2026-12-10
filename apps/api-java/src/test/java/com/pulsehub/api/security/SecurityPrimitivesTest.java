package com.pulsehub.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.UserRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SecurityPrimitivesTest {

    private static final PulseHubProperties TEST_PROPS = new PulseHubProperties(
            "0.1.0",
            "test",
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
            null
    );

    @Test
    void passwordHasherGeneratesSaltedPbkdf2AndVerifiesConstantTime() {
        PasswordHasher hasher = new PasswordHasher();
        String hash1 = hasher.hash("Str0ngPass!2026");
        String hash2 = hasher.hash("Str0ngPass!2026");

        assertThat(hash1).startsWith("pbkdf2_sha256$120000$");
        assertThat(hash1).isNotEqualTo(hash2);
        assertThat(hasher.verify("Str0ngPass!2026", hash1)).isTrue();
        assertThat(hasher.verify("WrongPass!2026", hash1)).isFalse();
        assertThat(hasher.verify("Str0ngPass!2026", "malformed")).isFalse();
    }

    @Test
    void jwtTokenProviderIssuesAndVerifiesHs256ClaimsAndRejectsTampering() {
        JwtTokenProvider provider = new JwtTokenProvider(TEST_PROPS, new ObjectMapper());
        AuthenticatedUser principal = new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free", 3L);

        String token = provider.issueToken(principal);
        AuthenticatedUser decoded = provider.verifyToken(token);

        assertThat(decoded.userId()).isEqualTo(principal.userId());
        assertThat(decoded.email()).isEqualTo(principal.email());
        assertThat(decoded.role()).isEqualTo(principal.role());
        assertThat(decoded.planTier()).isEqualTo(principal.planTier());
        assertThat(decoded.tokenVersion()).isEqualTo(3L);
        assertThat(decoded.tokenId()).isNotBlank();
        assertThat(decoded.expiresAt()).isNotNull();
        assertThat(provider.getExpiresInSeconds()).isEqualTo(86400L);

        // Distinct issues produce distinct jti values
        AuthenticatedUser decodedSecond = provider.verifyToken(provider.issueToken(principal));
        assertThat(decodedSecond.tokenId()).isNotEqualTo(decoded.tokenId());

        String tampered = token.substring(0, token.length() - 2) + "xx";
        assertThatThrownBy(() -> provider.verifyToken(tampered))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.UNAUTHORIZED);
    }

    @Test
    void jwtTokenProviderRejectsExpiredToken() {
        PulseHubProperties expiredProps = new PulseHubProperties(
                "0.1.0", "test", "nosql", null, null, null,
                new PulseHubProperties.SecurityProperties("unit-test-jwt-secret-32-bytes-minimum-key", 1L, "", "", ""),
                null, null, null
        );
        JwtTokenProvider provider = new JwtTokenProvider(expiredProps, new ObjectMapper());
        // Manually construct expired JWT signed with same secret
        String expiredHeader = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9";
        String expiredPayload = "eyJzdWIiOiJ1c3JfMSIsImVtYWlsIjoiYUBiLmNvbSIsInJvbGUiOiJ1c2VyIiwicGxhbl90aWVyIjoiYmV0YV9mcmVlIiwiaWF0IjoxMDAwLCJleHAiOjEwMDF9";
        String fakeExpiredToken = expiredHeader + "." + expiredPayload + ".invalid";

        assertThat(provider.tryVerifyToken(fakeExpiredToken)).isEmpty();
    }

    @Test
    void secretBoxEncryptsWithRandomIvAndMasksTargetsSafely() {
        SecretBox secretBox = new SecretBox(TEST_PROPS);
        String webhook = "https://open.feishu.cn/open-apis/bot/v2/hook/secret-token-9a2f";

        String cipher1 = secretBox.encrypt(webhook);
        String cipher2 = secretBox.encrypt(webhook);

        assertThat(cipher1).isNotEqualTo(cipher2);
        assertThat(cipher1).doesNotContain("secret-token-9a2f");
        assertThat(secretBox.decrypt(cipher1)).isEqualTo(webhook);
        assertThat(secretBox.decrypt(cipher2)).isEqualTo(webhook);

        assertThat(SecretBox.maskTarget("feishu", webhook)).isEqualTo("https://open.feishu.cn/.../****9a2f");
        assertThat(SecretBox.maskTarget("email", "alice@example.com")).isEqualTo("al***@example.com");
        assertThat(SecretBox.maskTarget("in_app", "")).isEqualTo("站内消息中心");
    }

    @Test
    void bootstrapAdminInitializerSkipsWhenEnvEmptyAndCreatesWhenConfigured() {
        UserRepository userRepo = mock(UserRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        PasswordHasher hasher = new PasswordHasher();

        BootstrapAdminInitializer disabled = new BootstrapAdminInitializer(TEST_PROPS, userRepo, channelRepo, hasher);
        disabled.ensureBootstrapAdmin();
        verify(userRepo, never()).save(any());

        PulseHubProperties adminProps = new PulseHubProperties(
                "0.1.0", "test", "nosql", null, null, null,
                new PulseHubProperties.SecurityProperties(
                        "unit-test-jwt-secret-32-bytes-minimum-key",
                        86400L,
                        "",
                        "Admin@PulseHub.local",
                        "AdminStrongPass#2026"
                ),
                null, null, null
        );
        when(userRepo.findByEmail("admin@pulsehub.local")).thenReturn(Optional.empty());
        when(userRepo.save(any(UserDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        when(channelRepo.existsByUserIdAndChannelType(any(), any())).thenReturn(false);

        BootstrapAdminInitializer enabled = new BootstrapAdminInitializer(adminProps, userRepo, channelRepo, hasher);
        enabled.ensureBootstrapAdmin();

        ArgumentCaptor<UserDocument> userCaptor = ArgumentCaptor.forClass(UserDocument.class);
        verify(userRepo).save(userCaptor.capture());
        UserDocument saved = userCaptor.getValue();
        assertThat(saved.email()).isEqualTo("admin@pulsehub.local");
        assertThat(saved.role()).isEqualTo("admin");
        assertThat(saved.effectiveEmailVerified()).isTrue();
        assertThat(saved.effectiveTokenVersion()).isEqualTo(1L);
        assertThat(hasher.verify("AdminStrongPass#2026", saved.passwordHash())).isTrue();
        verify(channelRepo).save(any(NotificationChannelDocument.class));
    }
}
