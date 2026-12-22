package com.pulsehub.api.notification;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.security.SafeUrlValidator;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Strict SSRF guard for Feishu, DingTalk, and WeCom webhook URLs.
 * Enforces HTTPS, official provider host allowlists (unless custom hosts are explicitly enabled),
 * and delegates IP/DNS validation (including IPv4-mapped IPv6) to {@link SafeUrlValidator}.
 */
@Component
public class WebhookUrlValidator {

    private static final Map<String, Set<String>> OFFICIAL_HOSTS = Map.of(
            "feishu", Set.of("open.feishu.cn", "open.larksuite.com"),
            "dingtalk", Set.of("oapi.dingtalk.com"),
            "wecom", Set.of("qyapi.weixin.qq.com")
    );

    private final PulseHubProperties properties;

    public WebhookUrlValidator(PulseHubProperties properties) {
        this.properties = properties;
    }

    public static String detectOfficialChannelType(String webhookUrl) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            return null;
        }
        try {
            String host = URI.create(webhookUrl.trim()).getHost();
            if (host == null || host.isBlank()) {
                return null;
            }
            String lower = SafeUrlValidator.stripIpv6Brackets(host).toLowerCase(Locale.ROOT);
            for (Map.Entry<String, Set<String>> entry : OFFICIAL_HOSTS.entrySet()) {
                if (entry.getValue().contains(lower)) {
                    return entry.getKey();
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    public URI validate(String channelType, String rawUrl) {
        String normalizedType = channelType == null ? "" : channelType.trim().toLowerCase(Locale.ROOT);
        if (!OFFICIAL_HOSTS.containsKey(normalizedType)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "unsupported webhook channel_type: " + channelType);
        }
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "webhook URL must not be blank");
        }

        URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (IllegalArgumentException ex) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid webhook URL format", ex);
        }

        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "webhook URL must use https://");
        }
        if (uri.getRawUserInfo() != null && !uri.getRawUserInfo().isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "webhook URL must not contain userinfo");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "webhook URL missing host");
        }
        String normalizedHost = SafeUrlValidator.stripIpv6Brackets(host).toLowerCase(Locale.ROOT);
        if (SafeUrlValidator.isForbiddenLocalHostname(normalizedHost)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "webhook URL host is forbidden");
        }

        if (SafeUrlValidator.isIpLiteral(normalizedHost)) {
            SafeUrlValidator.checkIpLiteralSafe(normalizedHost, "webhook");
        }

        boolean allowCustomHosts = properties.webhook().allowCustomHosts();
        Set<String> allowedHosts = OFFICIAL_HOSTS.get(normalizedType);
        boolean isOfficialHost = allowedHosts.contains(normalizedHost);
        if (!allowCustomHosts && !isOfficialHost) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "webhook host '" + normalizedHost + "' is not in official allowlist for " + normalizedType
            );
        }
        if (!allowCustomHosts && SafeUrlValidator.isIpLiteral(normalizedHost)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "raw IP webhook hosts are not allowed");
        }

        // Allow official provider hostnames in offline unit test/air-gapped validation environments.
        SafeUrlValidator.verifyResolvedAddresses(normalizedHost, "webhook");
        return uri;
    }
}
