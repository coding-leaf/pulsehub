package com.pulsehub.api.security;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Generates, hashes, rate-limits, verifies, and consumes 6-digit email OTP codes.
 * Uses Redis ({@link StringRedisTemplate}) as primary store with process-local TTL fallback.
 */
@Service
public class AuthOtpService {

    public static final String PURPOSE_REGISTER = "register";
    public static final String PURPOSE_RESET_PASSWORD = "reset_password";

    private static final Logger log = LoggerFactory.getLogger(AuthOtpService.class);
    private static final Set<String> VALID_PURPOSES = Set.of(PURPOSE_REGISTER, PURPOSE_RESET_PASSWORD);
    private static final String OTP_PREFIX = "pulse:auth:otp:";
    private static final String COOLDOWN_PREFIX = "pulse:auth:otp_cd:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final PulseHubProperties properties;
    private final SecureRandom secureRandom = new SecureRandom();
    private final ConcurrentHashMap<String, LocalOtpEntry> localOtpStore = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Instant> localCooldownStore = new ConcurrentHashMap<>();

    public AuthOtpService(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            PulseHubProperties properties
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public String normalizePurpose(String rawPurpose) {
        String normalized = rawPurpose == null ? "" : rawPurpose.trim().toLowerCase(Locale.ROOT);
        if (!VALID_PURPOSES.contains(normalized)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid email verification purpose");
        }
        return normalized;
    }

    public IssuedOtp issueCode(String rawPurpose, String rawEmail) {
        String purpose = normalizePurpose(rawPurpose);
        String email = normalizeEmail(rawEmail);
        if (email.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "email is required");
        }

        PulseHubProperties.AuthProperties authProps = properties.auth();
        int cooldownSeconds = authProps.otpCooldownSeconds();
        int ttlSeconds = authProps.otpTtlSeconds();

        String cooldownKey = COOLDOWN_PREFIX + purpose + ":" + email;
        if (isCooldownActive(cooldownKey)) {
            throw new PulseHubException(
                    ErrorCode.RATE_LIMITED,
                    "verification code recently sent; please wait " + cooldownSeconds + " seconds"
            );
        }

        String code = String.format(Locale.ROOT, "%06d", secureRandom.nextInt(1_000_000));
        String codeHash = hashCode(code);
        OtpPayload payload = new OtpPayload(codeHash, 0);
        String otpKey = OTP_PREFIX + purpose + ":" + email;

        saveOtp(otpKey, payload, Duration.ofSeconds(ttlSeconds));
        saveCooldown(cooldownKey, Duration.ofSeconds(cooldownSeconds));

        return new IssuedOtp(code, cooldownSeconds, ttlSeconds);
    }

    public void verifyAndConsume(String rawPurpose, String rawEmail, String rawCode) {
        String purpose = normalizePurpose(rawPurpose);
        String email = normalizeEmail(rawEmail);
        String candidate = rawCode == null ? "" : rawCode.trim();
        String otpKey = OTP_PREFIX + purpose + ":" + email;

        StoredOtp stored = loadOtp(otpKey);
        if (stored == null) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid or expired verification code");
        }

        if (candidate.matches("\\d{6}") && verifyCodeHash(candidate, stored.payload().codeHash())) {
            deleteOtp(otpKey);
            return;
        }

        int nextAttempts = stored.payload().attempts() + 1;
        int maxAttempts = properties.auth().otpMaxAttempts();
        if (nextAttempts >= maxAttempts) {
            deleteOtp(otpKey);
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "verification code invalidated after too many failed attempts"
            );
        }

        OtpPayload updatedPayload = new OtpPayload(stored.payload().codeHash(), nextAttempts);
        updateOtpAttempts(otpKey, updatedPayload, stored.remainingTtl());
        throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid or expired verification code");
    }

    public void clearIssuedCode(String rawPurpose, String rawEmail) {
        String purpose = normalizePurpose(rawPurpose);
        String email = normalizeEmail(rawEmail);
        if (email.isBlank()) {
            return;
        }
        String otpKey = OTP_PREFIX + purpose + ":" + email;
        String cooldownKey = COOLDOWN_PREFIX + purpose + ":" + email;
        deleteOtp(otpKey);
        deleteCooldown(cooldownKey);
    }

    private boolean isCooldownActive(String cooldownKey) {
        Instant localExpiry = localCooldownStore.get(cooldownKey);
        if (localExpiry != null) {
            if (localExpiry.isAfter(Instant.now())) {
                return true;
            }
            localCooldownStore.remove(cooldownKey, localExpiry);
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(cooldownKey));
        } catch (Exception ex) {
            log.warn("Redis unavailable while checking OTP cooldown key={}: {}", cooldownKey, ex.getMessage());
            return false;
        }
    }

    private void saveCooldown(String cooldownKey, Duration ttl) {
        try {
            redisTemplate.opsForValue().set(cooldownKey, "1", ttl);
            localCooldownStore.remove(cooldownKey);
        } catch (Exception ex) {
            log.warn("Redis unavailable while writing OTP cooldown key={}; using local fallback: {}",
                    cooldownKey, ex.getMessage());
            localCooldownStore.put(cooldownKey, Instant.now().plus(ttl));
        }
    }

    private void saveOtp(String otpKey, OtpPayload payload, Duration ttl) {
        String serialized = serialize(payload);
        try {
            redisTemplate.opsForValue().set(otpKey, serialized, ttl);
            localOtpStore.remove(otpKey);
        } catch (Exception ex) {
            log.warn("Redis unavailable while saving OTP key={}; using local fallback: {}",
                    otpKey, ex.getMessage());
            localOtpStore.put(otpKey, new LocalOtpEntry(payload, Instant.now().plus(ttl)));
        }
    }

    private void updateOtpAttempts(String otpKey, OtpPayload payload, Duration remainingTtl) {
        Duration effectiveTtl = (remainingTtl != null && remainingTtl.getSeconds() >= 1L)
                ? remainingTtl
                : Duration.ofSeconds(Math.max(60, properties.auth().otpTtlSeconds()));
        saveOtp(otpKey, payload, effectiveTtl);
    }

    private StoredOtp loadOtp(String otpKey) {
        try {
            String raw = redisTemplate.opsForValue().get(otpKey);
            if (raw != null && !raw.isBlank()) {
                OtpPayload payload = objectMapper.readValue(raw, OtpPayload.class);
                Long ttlSeconds = redisTemplate.getExpire(otpKey, TimeUnit.SECONDS);
                Duration remaining = (ttlSeconds != null && ttlSeconds > 0L)
                        ? Duration.ofSeconds(ttlSeconds)
                        : Duration.ofSeconds(properties.auth().otpTtlSeconds());
                return new StoredOtp(payload, remaining);
            }
            return loadLocalOtp(otpKey);
        } catch (Exception ex) {
            log.warn("Redis unavailable while reading OTP key={}; checking local fallback: {}",
                    otpKey, ex.getMessage());
            return loadLocalOtp(otpKey);
        }
    }

    private StoredOtp loadLocalOtp(String otpKey) {
        LocalOtpEntry local = localOtpStore.get(otpKey);
        if (local == null) {
            return null;
        }
        Instant now = Instant.now();
        if (!local.expiresAt().isAfter(now)) {
            localOtpStore.remove(otpKey, local);
            return null;
        }
        return new StoredOtp(local.payload(), Duration.between(now, local.expiresAt()));
    }

    private void deleteOtp(String otpKey) {
        localOtpStore.remove(otpKey);
        try {
            redisTemplate.delete(otpKey);
        } catch (Exception ex) {
            log.warn("Redis unavailable while deleting OTP key={}: {}", otpKey, ex.getMessage());
        }
    }

    private void deleteCooldown(String cooldownKey) {
        localCooldownStore.remove(cooldownKey);
        try {
            redisTemplate.delete(cooldownKey);
        } catch (Exception ex) {
            log.warn("Redis unavailable while deleting OTP cooldown key={}: {}", cooldownKey, ex.getMessage());
        }
    }

    private String hashCode(String code) {
        byte[] salt = new byte[16];
        secureRandom.nextBytes(salt);
        String saltHex = HexFormat.of().formatHex(salt);
        byte[] digest = sha256(saltHex + ":" + code);
        return saltHex + ":" + HexFormat.of().formatHex(digest);
    }

    private boolean verifyCodeHash(String candidate, String storedHash) {
        if (storedHash == null) {
            return false;
        }
        int sep = storedHash.indexOf(':');
        if (sep <= 0 || sep == storedHash.length() - 1) {
            return false;
        }
        String saltHex = storedHash.substring(0, sep);
        String expectedHex = storedHash.substring(sep + 1);
        try {
            byte[] expectedBytes = HexFormat.of().parseHex(expectedHex);
            byte[] actualBytes = sha256(saltHex + ":" + candidate);
            return MessageDigest.isEqual(expectedBytes, actualBytes);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static byte[] sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private String serialize(OtpPayload payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize OTP payload", ex);
        }
    }

    private static String normalizeEmail(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    public record IssuedOtp(
            String code,
            int cooldownSeconds,
            int expiresInSeconds
    ) {
    }

    private record OtpPayload(
            @JsonProperty("code_hash") String codeHash,
            @JsonProperty("attempts") int attempts
    ) {
    }

    private record LocalOtpEntry(OtpPayload payload, Instant expiresAt) {
    }

    private record StoredOtp(OtpPayload payload, Duration remainingTtl) {
    }
}
