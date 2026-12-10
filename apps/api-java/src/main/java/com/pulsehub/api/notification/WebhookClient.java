package com.pulsehub.api.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.security.SecretBox;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Pure JDK {@link HttpClient} webhook dispatcher for Feishu, DingTalk, and WeCom.
 * Re-validates URLs via {@link WebhookUrlValidator} prior to every outbound call.
 */
@Component
public class WebhookClient {

    private static final Logger log = LoggerFactory.getLogger(WebhookClient.class);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);

    private final WebhookUrlValidator urlValidator;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public WebhookClient(WebhookUrlValidator urlValidator, ObjectMapper objectMapper) {
        this(
                urlValidator,
                objectMapper,
                HttpClient.newBuilder()
                        .connectTimeout(CONNECT_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build()
        );
    }

    WebhookClient(WebhookUrlValidator urlValidator, ObjectMapper objectMapper, HttpClient httpClient) {
        this.urlValidator = urlValidator;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    public WebhookSendResult sendText(WebhookSendCommand command) {
        URI validatedUri = urlValidator.validate(command.channelType(), command.targetUrl());
        String maskedUrl = SecretBox.maskTarget(command.channelType(), command.targetUrl());
        try {
            String body = encodeBody(command.channelType(), command.text());
            HttpRequest request = HttpRequest.newBuilder(validatedUri)
                    .timeout(READ_TIMEOUT)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            if (!ok) {
                log.warn("Webhook delivery returned status={} channel_type={} target={}",
                        response.statusCode(), command.channelType(), maskedUrl);
                return new WebhookSendResult(
                        false,
                        "Webhook 目标返回异常状态（HTTP " + response.statusCode() + "）"
                );
            }
            return new WebhookSendResult(true, "Webhook 推送成功");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new WebhookSendResult(false, "Webhook 推送请求被中断，请稍后重试");
        } catch (Exception ex) {
            log.warn("Webhook delivery failed channel_type={} target={}: {}",
                    command.channelType(), maskedUrl, ex.getMessage());
            return new WebhookSendResult(false, "Webhook 连接超时或网络不可达");
        }
    }

    private String encodeBody(String channelType, String text) throws Exception {
        Map<String, Object> payload = "feishu".equalsIgnoreCase(channelType)
                ? Map.of("msg_type", "text", "content", Map.of("text", text))
                : Map.of("msgtype", "text", "text", Map.of("content", text));
        return objectMapper.writeValueAsString(payload);
    }

    public record WebhookSendCommand(
            String channelType,
            String targetUrl,
            String text
    ) {
    }

    public record WebhookSendResult(
            boolean delivered,
            String message
    ) {
    }
}
