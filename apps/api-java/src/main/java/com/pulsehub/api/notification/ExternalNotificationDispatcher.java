package com.pulsehub.api.notification;

import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.security.SecretBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Shared guarded decrypt + email/webhook delivery helper eliminating duplicate dispatch blocks
 * across notification channels, match delivery, digest delivery, inbox retries, and ops alerts.
 */
@Component
public class ExternalNotificationDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ExternalNotificationDispatcher.class);

    private final SecretBox secretBox;
    private final MailSender mailSender;
    private final WebhookClient webhookClient;

    public ExternalNotificationDispatcher(
            SecretBox secretBox,
            MailSender mailSender,
            WebhookClient webhookClient
    ) {
        this.secretBox = secretBox;
        this.mailSender = mailSender;
        this.webhookClient = webhookClient;
    }

    public DispatchResult dispatch(
            NotificationChannelDocument channel,
            String subject,
            String messageText,
            String decryptErrorMessage,
            String missingTargetMessage
    ) {
        String rawTarget;
        try {
            rawTarget = secretBox.decrypt(channel.targetEncrypted());
        } catch (IllegalStateException | IllegalArgumentException ex) {
            log.warn("Failed to decrypt target for channel_config_id={}: {}",
                    channel.channelConfigId(), ex.getMessage());
            return new DispatchResult(false, decryptErrorMessage);
        }
        if (rawTarget == null || rawTarget.isBlank()) {
            return new DispatchResult(false, missingTargetMessage);
        }
        return dispatchRaw(channel.channelType(), rawTarget, subject, messageText);
    }

    public DispatchResult dispatchRaw(
            String channelType,
            String rawTarget,
            String subject,
            String messageText
    ) {
        if ("email".equals(channelType)) {
            MailSender.MailSendResult res = mailSender.send(new MailSender.MailMessage(
                    rawTarget,
                    subject,
                    messageText
            ));
            return new DispatchResult(res.delivered(), res.delivered() ? null : res.detail());
        }
        WebhookClient.WebhookSendResult res = webhookClient.sendText(
                new WebhookClient.WebhookSendCommand(channelType, rawTarget, messageText)
        );
        return new DispatchResult(res.delivered(), res.delivered() ? null : res.message());
    }

    public record DispatchResult(boolean delivered, String errorMessage) {
    }
}
