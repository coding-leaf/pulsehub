package com.pulsehub.api.notification;

import com.pulsehub.api.security.SecretBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default {@link MailSender} implementation used when SMTP is not configured.
 * Records masked recipient and subject in structured logs without leaking plaintext emails.
 */
public class DevLogMailSender implements MailSender {

    private static final Logger log = LoggerFactory.getLogger(DevLogMailSender.class);

    @Override
    public MailSendResult send(MailMessage message) {
        String maskedRecipient = SecretBox.maskTarget("email", message.to());
        log.info("[DevLogMailSender] simulated email delivery to={} subject=\"{}\" body_chars={}",
                maskedRecipient,
                message.subject(),
                message.textBody() != null ? message.textBody().length() : 0);
        return new MailSendResult(true, "delivered via DevLogMailSender (SMTP not configured)");
    }
}
