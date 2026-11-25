package com.pulsehub.api.notification;

/**
 * Transport abstraction for email notifications, allowing offline {@link DevLogMailSender}
 * fallback or SMTP delivery when configured.
 */
public interface MailSender {

    MailSendResult send(MailMessage message);

    record MailMessage(
            String to,
            String subject,
            String textBody
    ) {
    }

    record MailSendResult(
            boolean delivered,
            String detail
    ) {
    }
}
