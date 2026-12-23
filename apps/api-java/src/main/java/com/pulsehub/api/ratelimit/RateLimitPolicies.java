package com.pulsehub.api.ratelimit;

import java.time.Duration;

/**
 * Standard sliding-window policies for auth, radar sync, channel mutations, and anonymous exports.
 */
public final class RateLimitPolicies {

    public static final RateLimitPolicy AUTH_REGISTER = new RateLimitPolicy("auth_register", 10, Duration.ofMinutes(10));
    public static final RateLimitPolicy AUTH_LOGIN = new RateLimitPolicy("auth_login", 20, Duration.ofMinutes(5));
    public static final RateLimitPolicy AUTH_OTP_SEND_IP = new RateLimitPolicy("auth_otp_send_ip", 15, Duration.ofMinutes(10));
    public static final RateLimitPolicy AUTH_OTP_SEND_EMAIL = new RateLimitPolicy("auth_otp_send_email", 5, Duration.ofMinutes(10));
    public static final RateLimitPolicy AUTH_PASSWORD_RESET = new RateLimitPolicy("auth_password_reset", 10, Duration.ofMinutes(10));
    public static final RateLimitPolicy AUTH_PASSWORD_CHANGE = new RateLimitPolicy("auth_password_change", 10, Duration.ofMinutes(10));
    public static final RateLimitPolicy AUTH_PROFILE_UPDATE = new RateLimitPolicy("auth_profile_update", 20, Duration.ofMinutes(10));
    public static final RateLimitPolicy RADAR_CREATE = new RateLimitPolicy("radar_create", 20, Duration.ofMinutes(10));
    public static final RateLimitPolicy CHANNEL_CREATE = new RateLimitPolicy("channel_create", 15, Duration.ofMinutes(10));
    public static final RateLimitPolicy CHANNEL_TEST = new RateLimitPolicy("channel_test", 10, Duration.ofMinutes(5));
    public static final RateLimitPolicy RSS_ROTATE = new RateLimitPolicy("rss_rotate", 10, Duration.ofMinutes(10));
    public static final RateLimitPolicy ANONYMOUS_EXPORT = new RateLimitPolicy("export_anon", 30, Duration.ofMinutes(10));
    public static final RateLimitPolicy ADMIN_CRAWL = new RateLimitPolicy("admin_crawl", 2, Duration.ofSeconds(30));
    public static final RateLimitPolicy AI_QA = new RateLimitPolicy("ai_qa", 10, Duration.ofSeconds(60));
    public static final RateLimitPolicy RADAR_DIGEST = new RateLimitPolicy("radar_digest", 5, Duration.ofSeconds(60));
    public static final RateLimitPolicy NOTIFICATION_RETRY = new RateLimitPolicy("notification_retry", 15, Duration.ofMinutes(10));
    public static final RateLimitPolicy EVENT_SUMMARIZE = new RateLimitPolicy("event_summarize", 5, Duration.ofMinutes(10));
    public static final RateLimitPolicy PERSONAL_RSS = new RateLimitPolicy("personal_rss", 60, Duration.ofMinutes(1));
    public static final RateLimitPolicy PUBLIC_EVENT_SEARCH = new RateLimitPolicy("public_event_search", 60, Duration.ofMinutes(1));
    public static final RateLimitPolicy ADMIN_SOURCE_TEST = new RateLimitPolicy("admin_source_test", 10, Duration.ofMinutes(5));
    public static final RateLimitPolicy BILLING_REDEEM = new RateLimitPolicy("billing_redeem", 10, Duration.ofMinutes(10));
    public static final RateLimitPolicy OPEN_API = new RateLimitPolicy("open_api", 60, Duration.ofSeconds(60));
    public static final RateLimitPolicy REPORT_GENERATE = new RateLimitPolicy("report_generate", 5, Duration.ofSeconds(60));
    public static final RateLimitPolicy PUBLIC_SHARE = new RateLimitPolicy("public_share", 60, Duration.ofSeconds(60));

    private RateLimitPolicies() {
    }
}
