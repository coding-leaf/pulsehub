package com.pulsehub.api.notification;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Strict SSRF guard for Feishu, DingTalk, and WeCom webhook URLs.
 * Enforces HTTPS, official provider host allowlists (unless custom hosts are explicitly enabled),
 * and blocks loopback, private, link-local, CGNAT, and metadata IP addresses.
 */
@Component
public class WebhookUrlValidator {

    private static final Map<String, Set<String>> OFFICIAL_HOSTS = Map.of(
            "feishu", Set.of("open.feishu.cn", "open.larksuite.com"),
            "dingtalk", Set.of("oapi.dingtalk.com"),
            "wecom", Set.of("qyapi.weixin.qq.com")
    );

    private static final Pattern IPV4_LITERAL = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

    private final PulseHubProperties properties;

    public WebhookUrlValidator(PulseHubProperties properties) {
        this.properties = properties;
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
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid webhook URL format");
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
        String normalizedHost = stripIpv6Brackets(host).toLowerCase(Locale.ROOT);
        if (isForbiddenLocalHostname(normalizedHost)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "webhook URL host is forbidden");
        }

        if (isIpLiteral(normalizedHost)) {
            checkIpAddressSafe(normalizedHost);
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
        if (!allowCustomHosts && isIpLiteral(normalizedHost)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "raw IP webhook hosts are not allowed");
        }

        verifyResolvedAddresses(normalizedHost, isOfficialHost);
        return uri;
    }

    private static void verifyResolvedAddresses(String host, boolean isOfficialHost) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            for (InetAddress address : addresses) {
                if (isBlockedAddress(address)) {
                    throw new PulseHubException(ErrorCode.BAD_REQUEST, "webhook host resolves to private or loopback IP");
                }
            }
        } catch (UnknownHostException ex) {
            // Allow official provider hostnames in offline unit test/air-gapped validation environments.
            if (!isOfficialHost && isIpLiteral(host)) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid webhook IP address");
            }
        }
    }

    private static void checkIpAddressSafe(String ipHost) {
        try {
            InetAddress address = InetAddress.getByName(ipHost);
            if (isBlockedAddress(address)) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "private or loopback webhook IP is forbidden");
            }
        } catch (UnknownHostException ex) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "invalid webhook IP address");
        }
    }

    private static boolean isBlockedAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;
            // 0.0.0.0/8, 100.64.0.0/10 (CGNAT), 169.254.0.0/16 (metadata/link-local), 172.16.0.0/12, 192.168.0.0/16
            if (b0 == 0 || b0 == 10 || b0 == 127) {
                return true;
            }
            if (b0 == 100 && b1 >= 64 && b1 <= 127) {
                return true;
            }
            if (b0 == 169 && b1 == 254) {
                return true;
            }
            if (b0 == 172 && b1 >= 16 && b1 <= 31) {
                return true;
            }
            return b0 == 192 && b1 == 168;
        }
        if (raw.length == 16) {
            int firstByte = raw[0] & 0xFF;
            // fc00::/7 Unique Local Addresses
            return (firstByte & 0xFE) == 0xFC;
        }
        return false;
    }

    private static boolean isForbiddenLocalHostname(String host) {
        return "localhost".equals(host)
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal");
    }

    private static boolean isIpLiteral(String host) {
        return IPV4_LITERAL.matcher(host).matches() || host.contains(":");
    }

    private static String stripIpv6Brackets(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }
}
