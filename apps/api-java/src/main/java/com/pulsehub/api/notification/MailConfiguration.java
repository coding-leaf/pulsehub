package com.pulsehub.api.notification;

import com.pulsehub.api.config.PulseHubProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/**
 * Deterministic {@link MailSender} wiring: uses {@link SmtpMailSender} when {@code SMTP_HOST} is configured,
 * otherwise falls back to {@link DevLogMailSender}.
 */
@Configuration
public class MailConfiguration {

    @Bean
    public MailSender mailSender(PulseHubProperties properties) {
        if (properties.smtp() != null && StringUtils.hasText(properties.smtp().host())) {
            return new SmtpMailSender(properties);
        }
        return new DevLogMailSender();
    }
}
