package com.pulsehub.api.security;

import com.pulsehub.api.config.PulseHubProperties;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM symmetric encryption helper for sensitive notification targets
 * and deterministic masking for API responses/logs.
 */
@Component
public class SecretBox {

    private static final String CIPHER_SPEC = "AES/GCM/NoPadding";
    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey secretKey;
    private final SecureRandom secureRandom = new SecureRandom();

    public SecretBox(PulseHubProperties properties) {
        PulseHubProperties.SecurityProperties sec = properties.security();
        boolean isProd = properties.env() != null && "prod".equalsIgnoreCase(properties.env().trim());
        String encryptionSecret = sec.encryptionSecret();
        String rawSecret;
        if (encryptionSecret != null && !encryptionSecret.isBlank()) {
            rawSecret = encryptionSecret;
        } else if (isProd) {
            throw new IllegalStateException("PULSEHUB_ENCRYPTION_SECRET must be explicitly configured in prod");
        } else {
            rawSecret = sec.jwtSecret();
        }
        this.secretKey = deriveAes256Key(rawSecret);
    }

    public String encrypt(String plaintext) {
        if (plaintext == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(CIPHER_SPEC);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            ByteBuffer buffer = ByteBuffer.allocate(iv.length + ciphertext.length);
            buffer.put(iv);
            buffer.put(ciphertext);
            return PREFIX + Base64.getEncoder().encodeToString(buffer.array());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("AES-256-GCM encryption failed", ex);
        }
    }

    public String decrypt(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return null;
        }
        String payload = ciphertext.startsWith(PREFIX)
                ? ciphertext.substring(PREFIX.length())
                : ciphertext;
        try {
            byte[] combined = Base64.getDecoder().decode(payload);
            if (combined.length <= IV_BYTES) {
                throw new IllegalArgumentException("ciphertext too short");
            }
            byte[] iv = new byte[IV_BYTES];
            byte[] encrypted = new byte[combined.length - IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            System.arraycopy(combined, IV_BYTES, encrypted, 0, encrypted.length);

            Cipher cipher = Cipher.getInstance(CIPHER_SPEC);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] plainBytes = cipher.doFinal(encrypted);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("AES-256-GCM decryption failed", ex);
        }
    }

    public static String maskTarget(String channelType, String rawTarget) {
        String type = channelType == null ? "" : channelType.trim().toLowerCase(Locale.ROOT);
        if ("in_app".equals(type)) {
            return "站内消息中心";
        }
        if ("rss".equals(type)) {
            return "个人安全 RSS";
        }
        if (rawTarget == null || rawTarget.isBlank()) {
            return "****";
        }
        String trimmed = rawTarget.trim();
        if ("email".equals(type)) {
            return maskEmail(trimmed);
        }
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return maskWebhookUrl(trimmed);
        }
        return "****" + tail4(trimmed);
    }

    private static String maskEmail(String email) {
        int atIndex = email.indexOf('@');
        if (atIndex <= 0) {
            return "****";
        }
        String local = email.substring(0, atIndex);
        String domain = email.substring(atIndex);
        int visible = Math.min(2, local.length());
        return local.substring(0, visible) + "***" + domain;
    }

    private static String maskWebhookUrl(String url) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme() != null ? uri.getScheme() : "https";
            String host = uri.getHost() != null ? uri.getHost() : "webhook";
            return scheme + "://" + host + "/.../****" + tail4(url);
        } catch (IllegalArgumentException ex) {
            return "https://.../****" + tail4(url);
        }
    }

    private static String tail4(String value) {
        return value.length() >= 4 ? value.substring(value.length() - 4) : value;
    }

    private static SecretKey deriveAes256Key(String secret) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] keyBytes = digest.digest(secret.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(keyBytes, "AES");
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
