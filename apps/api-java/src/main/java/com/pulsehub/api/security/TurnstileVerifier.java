package com.pulsehub.api.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Pure JDK {@link HttpClient} Cloudflare Turnstile verifier.
 * Automatically bypassed when {@code pulsehub.auth.turnstile-secret-key} is blank.
 */
@Component
public class TurnstileVerifier {

    private static final Logger log = LoggerFactory.getLogger(TurnstileVerifier.class);
    private static final URI DEFAULT_VERIFY_URI = URI.create("https://challenges.cloudflare.com/turnstile/v0/siteverify");
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);

    private final PulseHubProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final URI verifyUri;

    @Autowired
    public TurnstileVerifier(PulseHubProperties properties, ObjectMapper objectMapper) {
        this(
                properties,
                objectMapper,
                HttpClient.newBuilder()
                        .connectTimeout(CONNECT_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build(),
                DEFAULT_VERIFY_URI
        );
    }

    public TurnstileVerifier(
            PulseHubProperties properties,
            ObjectMapper objectMapper,
            HttpClient httpClient,
            URI verifyUri
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.verifyUri = verifyUri != null ? verifyUri : DEFAULT_VERIFY_URI;
    }

    public boolean isEnabled() {
        PulseHubProperties.AuthProperties auth = properties.auth();
        return auth != null && auth.turnstileSecretKey() != null && !auth.turnstileSecretKey().isBlank();
    }

    public String siteKey() {
        PulseHubProperties.AuthProperties auth = properties.auth();
        return auth != null && auth.turnstileSiteKey() != null ? auth.turnstileSiteKey() : "";
    }

    public void verify(String token, String remoteIp) {
        if (!isEnabled()) {
            return;
        }
        if (token == null || token.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "human verification token is required");
        }

        String secret = properties.auth().turnstileSecretKey();
        StringBuilder form = new StringBuilder();
        form.append("secret=").append(urlEncode(secret));
        form.append("&response=").append(urlEncode(token.trim()));
        if (remoteIp != null && !remoteIp.isBlank()) {
            form.append("&remoteip=").append(urlEncode(remoteIp.trim()));
        }

        try {
            HttpRequest request = HttpRequest.newBuilder(verifyUri)
                    .timeout(READ_TIMEOUT)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form.toString(), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            if (response.statusCode() >= 500) {
                log.warn("Turnstile verification upstream error HTTP {}", response.statusCode());
                throw new PulseHubException(
                        ErrorCode.DEPENDENCY_UNAVAILABLE,
                        "human verification service unavailable"
                );
            }
            if (response.statusCode() != 200) {
                log.warn("Turnstile verification returned HTTP {}", response.statusCode());
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "human verification failed");
            }

            JsonNode root = objectMapper.readTree(response.body());
            if (!root.path("success").asBoolean(false)) {
                log.warn("Turnstile verification rejected token error_codes={}", root.path("error-codes"));
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "human verification failed");
            }
        } catch (PulseHubException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "human verification interrupted", ex);
        } catch (HttpTimeoutException ex) {
            log.warn("Turnstile verification timed out: {}", ex.getMessage());
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "human verification service timed out", ex);
        } catch (IOException ex) {
            log.warn("Turnstile verification network error: {}", ex.getMessage());
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "human verification service unavailable", ex);
        } catch (Exception ex) {
            log.warn("Turnstile verification error: {}", ex.getMessage());
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "human verification failed", ex);
        }
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
