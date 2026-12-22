package com.pulsehub.api.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;

class SecurityHardeningTest {

    private static final String STRONG_JWT = "a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6-jwt";
    private static final String STRONG_ENC = "z9y8x7w6v5u4t3s2r1q0p9o8n7m6l5k4-enc";

    private static PulseHubProperties props(String env, String jwtSecret, String encryptionSecret) {
        return new PulseHubProperties(
                "0.1.0",
                env,
                "mongodb+redis+qdrant",
                "http://127.0.0.1:8080",
                "http://127.0.0.1:5173",
                List.of("http://127.0.0.1:5173"),
                new PulseHubProperties.SecurityProperties(jwtSecret, 86400L, encryptionSecret, "", ""),
                null,
                null,
                null
        );
    }

    @Test
    void productionSecurityValidatorAllowsDevAndTestWithoutStrictSecrets() {
        new ProductionSecurityValidator(props("dev", "", "")).afterSingletonsInstantiated();
        new ProductionSecurityValidator(props("test", "short", "short")).afterSingletonsInstantiated();
        new ProductionSecurityValidator(props("dev", "dev-placeholder-change-before-deploy-32bytes-min", ""))
                .afterSingletonsInstantiated();
    }

    @Test
    void productionSecurityValidatorFailsFastInProdOnWeakBlankPlaceholderOrDuplicateSecrets() {
        // Blank JWT (defaults to placeholder in SecurityProperties)
        assertThatThrownBy(() -> new ProductionSecurityValidator(props("prod", "", STRONG_ENC))
                .afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");

        // Short JWT (< 32 bytes)
        assertThatThrownBy(() -> new ProductionSecurityValidator(props("prod", "short-jwt-key", STRONG_ENC))
                .afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32");

        // Placeholder markers in JWT
        for (String badJwt : List.of(
                "my-placeholder-secret-value-longer-than-32-bytes",
                "please-change-this-secret-value-longer-than-32-bytes",
                "dev-change-before-deploy-secret-longer-than-32-bytes"
        )) {
            assertThatThrownBy(() -> new ProductionSecurityValidator(props("PROD", badJwt, STRONG_ENC))
                    .afterSingletonsInstantiated())
                    .isInstanceOf(IllegalStateException.class);
        }

        // Blank encryptionSecret
        assertThatThrownBy(() -> new ProductionSecurityValidator(props("prod", STRONG_JWT, ""))
                .afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PULSEHUB_ENCRYPTION_SECRET");

        // Short encryptionSecret (< 32 bytes)
        assertThatThrownBy(() -> new ProductionSecurityValidator(props("prod", STRONG_JWT, "short-enc-key"))
                .afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32");

        // Placeholder markers in encryptionSecret
        for (String badEnc : List.of(
                "my-placeholder-encryption-key-longer-than-32-bytes",
                "please-change-this-encryption-key-longer-than-32-bytes"
        )) {
            assertThatThrownBy(() -> new ProductionSecurityValidator(props("prod", STRONG_JWT, badEnc))
                    .afterSingletonsInstantiated())
                    .isInstanceOf(IllegalStateException.class);
        }

        // Duplicate secrets (encryptionSecret == jwtSecret)
        assertThatThrownBy(() -> new ProductionSecurityValidator(props("prod", STRONG_JWT, STRONG_JWT))
                .afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must not equal");

        // Valid strong distinct secrets pass
        new ProductionSecurityValidator(props("prod", STRONG_JWT, STRONG_ENC)).afterSingletonsInstantiated();
    }

    @Test
    void secretBoxRefusesFallbackToJwtSecretInProdAndAllowsInDev() {
        assertThatThrownBy(() -> new SecretBox(props("prod", STRONG_JWT, "")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PULSEHUB_ENCRYPTION_SECRET");

        SecretBox prodBox = new SecretBox(props("prod", STRONG_JWT, STRONG_ENC));
        String cipher = prodBox.encrypt("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        assertThat(prodBox.decrypt(cipher)).isEqualTo("https://open.feishu.cn/open-apis/bot/v2/hook/abc");

        // Dev keeps fallback so local workflows & unit tests remain ergonomic
        SecretBox devBox = new SecretBox(props("dev", STRONG_JWT, ""));
        String devCipher = devBox.encrypt("secret-value");
        assertThat(devBox.decrypt(devCipher)).isEqualTo("secret-value");
    }

    @Test
    void authContextClientIpIgnoresSpoofedHeadersFromPublicRemoteAddr() {
        for (String publicIp : List.of("203.0.113.55", "8.8.8.8", "172.32.0.1", "192.169.1.1", "2001:db8::1")) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.setRemoteAddr(publicIp);
            request.addHeader("X-Real-IP", "1.2.3.4");
            request.addHeader("X-Forwarded-For", "5.6.7.8, 9.10.11.12");

            assertThat(AuthContext.clientIp(request)).isEqualTo(publicIp);
        }

        MockHttpServletRequest blankRemote = new MockHttpServletRequest();
        blankRemote.setRemoteAddr("");
        blankRemote.addHeader("X-Forwarded-For", "5.6.7.8");
        assertThat(AuthContext.clientIp(blankRemote)).isEqualTo("unknown");
    }

    @Test
    void authContextClientIpHonorsRealIpAndFirstXffHopFromTrustedProxies() {
        for (String proxyIp : List.of(
                "127.0.0.1",
                "127.0.1.5",
                "::1",
                "0:0:0:0:0:0:0:1",
                "10.0.0.2",
                "172.16.0.5",
                "172.31.255.254",
                "192.168.1.10",
                "::ffff:10.0.0.8"
        )) {
            MockHttpServletRequest withBoth = new MockHttpServletRequest();
            withBoth.setRemoteAddr(proxyIp);
            withBoth.addHeader("X-Real-IP", "198.51.100.10");
            withBoth.addHeader("X-Forwarded-For", "203.0.113.99, 10.0.0.2");
            assertThat(AuthContext.clientIp(withBoth)).isEqualTo("198.51.100.10");

            MockHttpServletRequest withXffOnly = new MockHttpServletRequest();
            withXffOnly.setRemoteAddr(proxyIp);
            withXffOnly.addHeader("X-Forwarded-For", "203.0.113.99, 10.0.0.2");
            assertThat(AuthContext.clientIp(withXffOnly)).isEqualTo("203.0.113.99");

            MockHttpServletRequest noHeaders = new MockHttpServletRequest();
            noHeaders.setRemoteAddr(proxyIp);
            assertThat(AuthContext.clientIp(noHeaders)).isEqualTo(proxyIp);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void loginLockoutServiceUsesExpectedRedisKeysAndTtl() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment("pulse:auth:login_fail:alice@example.com"))
                .thenReturn(1L, 2L, 3L, 4L, 5L);

        LoginLockoutService service = new LoginLockoutService(redis);
        for (int i = 0; i < 5; i++) {
            service.recordFailure("  Alice@Example.com ");
        }

        verify(redis).expire("pulse:auth:login_fail:alice@example.com", Duration.ofMinutes(15));
        verify(valueOps).set("pulse:auth:login_lock:alice@example.com", "1", Duration.ofMinutes(15));
        verify(redis).delete("pulse:auth:login_fail:alice@example.com");

        when(redis.hasKey("pulse:auth:login_lock:alice@example.com")).thenReturn(true);
        assertThatThrownBy(() -> service.checkNotLocked("ALICE@example.com"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.RATE_LIMITED);

        service.clearFailures("alice@example.com");
        verify(redis).delete("pulse:auth:login_lock:alice@example.com");
    }
}
