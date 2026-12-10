package com.pulsehub.api.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Pure JDK HS256 JWT issuer and verifier with 24-hour default TTL,
 * per-token {@code jti}, and user-level {@code tv} (token version) claims.
 */
@Component
public class JwtTokenProvider {

    private static final String HMAC_ALG = "HmacSHA256";
    private static final Base64.Encoder B64_URL_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_URL_DEC = Base64.getUrlDecoder();

    private final ObjectMapper objectMapper;
    private final byte[] secretBytes;
    private final long ttlSeconds;
    private final SecureRandom secureRandom = new SecureRandom();

    public JwtTokenProvider(PulseHubProperties properties, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        PulseHubProperties.SecurityProperties sec = properties.security();
        this.secretBytes = sec.jwtSecret().getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = sec.jwtTtlSeconds();
    }

    public String issueToken(AuthenticatedUser user) {
        Instant now = Instant.now();
        long iat = now.getEpochSecond();
        long exp = iat + ttlSeconds;
        long tv = user.tokenVersion() > 0L ? user.tokenVersion() : 1L;
        String jti = (user.tokenId() != null && !user.tokenId().isBlank())
                ? user.tokenId().trim()
                : generateTokenId();

        Map<String, Object> header = Map.of("alg", "HS256", "typ", "JWT");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", user.userId());
        payload.put("email", user.email());
        payload.put("role", user.role());
        payload.put("plan_tier", user.planTier());
        payload.put("tv", tv);
        payload.put("jti", jti);
        payload.put("iat", iat);
        payload.put("exp", exp);

        try {
            String headerSegment = B64_URL_ENC.encodeToString(objectMapper.writeValueAsBytes(header));
            String payloadSegment = B64_URL_ENC.encodeToString(objectMapper.writeValueAsBytes(payload));
            String signingInput = headerSegment + "." + payloadSegment;
            String signatureSegment = B64_URL_ENC.encodeToString(sign(signingInput));
            return signingInput + "." + signatureSegment;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to issue JWT", ex);
        }
    }

    public AuthenticatedUser verifyToken(String token) {
        return tryVerifyToken(token)
                .orElseThrow(() -> new PulseHubException(ErrorCode.UNAUTHORIZED, "invalid or expired token"));
    }

    public Optional<AuthenticatedUser> tryVerifyToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            JsonNode headerNode = objectMapper.readTree(B64_URL_DEC.decode(parts[0]));
            if (!"HS256".equals(headerNode.path("alg").asText())) {
                return Optional.empty();
            }

            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = sign(signingInput);
            byte[] actualSig = B64_URL_DEC.decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                return Optional.empty();
            }

            JsonNode claims = objectMapper.readTree(B64_URL_DEC.decode(parts[1]));
            long exp = claims.path("exp").asLong(0L);
            if (exp <= Instant.now().getEpochSecond()) {
                return Optional.empty();
            }

            String sub = claims.path("sub").asText("");
            String email = claims.path("email").asText("");
            String role = claims.path("role").asText("user");
            String planTier = claims.path("plan_tier").asText("beta_free");
            long tokenVersion = claims.path("tv").asLong(1L);
            if (tokenVersion <= 0L) {
                tokenVersion = 1L;
            }
            String tokenId = claims.path("jti").asText("");
            if (sub.isBlank() || email.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new AuthenticatedUser(
                    sub,
                    email,
                    role,
                    planTier,
                    tokenVersion,
                    tokenId,
                    Instant.ofEpochSecond(exp)
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    public long getExpiresInSeconds() {
        return ttlSeconds;
    }

    private String generateTokenId() {
        byte[] bytes = new byte[16];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private byte[] sign(String signingInput) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALG);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALG));
            return mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }
}
