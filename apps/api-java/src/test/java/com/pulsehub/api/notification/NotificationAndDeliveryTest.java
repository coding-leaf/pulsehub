package com.pulsehub.api.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.api.dto.NotificationItemResponse;
import com.pulsehub.api.api.dto.NotificationPageResponse;
import com.pulsehub.api.api.dto.NotificationQuery;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.IntelReportDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.RadarMatchPayload;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.IntelReportRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.SecretBox;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

class NotificationAndDeliveryTest {

    private static final PulseHubProperties PROPS = new PulseHubProperties(
            "0.1.0", "test", "nosql",
            "http://127.0.0.1:8080", "http://127.0.0.1:5173",
            List.of("http://127.0.0.1:5173"),
            new PulseHubProperties.SecurityProperties("test-jwt-secret-key-32-bytes-minimum", 86400L, "", "", ""),
            null,
            new PulseHubProperties.WebhookProperties(false),
            null
    );

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void webhookUrlValidatorEnforcesHttpsAllowlistAndBlocksSsrf() {
        WebhookUrlValidator validator = new WebhookUrlValidator(PROPS);

        assertThat(validator.validate("feishu", "https://open.feishu.cn/open-apis/bot/v2/hook/abc").getHost())
                .isEqualTo("open.feishu.cn");
        assertThat(validator.validate("dingtalk", "https://oapi.dingtalk.com/robot/send?access_token=xyz").getHost())
                .isEqualTo("oapi.dingtalk.com");
        assertThat(validator.validate("wecom", "https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=123").getHost())
                .isEqualTo("qyapi.weixin.qq.com");

        for (String badUrl : List.of(
                "http://open.feishu.cn/open-apis/bot/v2/hook/abc",
                "https://evil.example.com/hook",
                "https://localhost/hook",
                "https://127.0.0.1/hook",
                "https://10.0.0.1/hook",
                "https://172.16.0.5/hook",
                "https://192.168.1.10/hook",
                "https://169.254.169.254/latest/meta-data",
                "https://[::1]/hook",
                "https://user:pass@open.feishu.cn/hook"
        )) {
            assertThatThrownBy(() -> validator.validate("feishu", badUrl))
                    .as("Expected SSRF rejection for %s", badUrl)
                    .isInstanceOf(PulseHubException.class)
                    .extracting("errorCode")
                    .isEqualTo(ErrorCode.BAD_REQUEST);
        }

        PulseHubProperties customHostProps = new PulseHubProperties(
                "0.1.0", "test", "nosql", null, null, null, null, null,
                new PulseHubProperties.WebhookProperties(true), null
        );
        WebhookUrlValidator customValidator = new WebhookUrlValidator(customHostProps);
        assertThat(customValidator.validate("feishu", "https://hooks.custom-public.example/abc").getHost())
                .isEqualTo("hooks.custom-public.example");
        assertThatThrownBy(() -> customValidator.validate("feishu", "https://127.0.0.1/hook"))
                .isInstanceOf(PulseHubException.class);
    }

    @Test
    void radarMatchDeliveryFailsClosedWhenEventNotPassed() throws Exception {
        EventRepository eventRepo = mock(EventRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        QuotaService quotaService = mock(QuotaService.class);
        WebhookClient webhookClient = mock(WebhookClient.class);
        MailSender mailSender = new DevLogMailSender();

        RadarMatchDeliveryService service = new RadarMatchDeliveryService(
                objectMapper, eventRepo, radarRepo, userRepo, channelRepo, deliveryRepo,
                mongoTemplate, quotaService, new SecretBox(PROPS), webhookClient, mailSender, PROPS
        );

        when(eventRepo.findByEventIdAndSafetyStatus("evt_blocked", "passed")).thenReturn(Optional.empty());
        String payload = objectMapper.writeValueAsString(new RadarMatchPayload(
                "rad_1", "usr_1", "evt_blocked", "ai_tech", 0.9, List.of("AI"), "rm:usr_1:rad_1:evt_blocked"
        ));
        service.processMatchEnvelope(new StreamEnvelope(
                "evt_msg_1", "radar.matched", "0.3", Instant.now(), "tr_1", "worker-py", payload
        ));

        verifyNoInteractions(quotaService, deliveryRepo, webhookClient);
    }

    @Test
    void radarMatchDeliveryEnforcesIdempotencyAndDispatchesChannels() throws Exception {
        EventRepository eventRepo = mock(EventRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        QuotaService quotaService = mock(QuotaService.class);
        WebhookClient webhookClient = mock(WebhookClient.class);
        MailSender mailSender = mock(MailSender.class);
        SecretBox secretBox = new SecretBox(PROPS);

        RadarMatchDeliveryService service = new RadarMatchDeliveryService(
                objectMapper, eventRepo, radarRepo, userRepo, channelRepo, deliveryRepo,
                mongoTemplate, quotaService, secretBox, webhookClient, mailSender, PROPS
        );

        EventDocument passedEvent = new EventDocument(
                "e1", "evt_1", "evt_1", "business_industry", "国产核电新项目开工", "客观导语", null,
                List.of(), List.of(), List.of(), List.of(), List.of("新华社"), 2, 2,
                "passed", true, 88.0, Instant.now(), Instant.now(), "0.2"
        );
        RadarRuleDocument radar = new RadarRuleDocument(
                "r1", "rad_1", "usr_1", "usr_1", "核电雷达", List.of("核电"), List.of(),
                "核电项目", List.of(), null, 0.62, true, null, Instant.now(), Instant.now(), "0.3"
        );
        UserDocument user = new UserDocument(
                "u1", "usr_1", "usr_1", "alice@example.com", "Alice", "hash", "user",
                "beta_free", List.of(), "tok", "active", Instant.now(), Instant.now(), "0.3"
        );
        NotificationChannelDocument inApp = new NotificationChannelDocument(
                "c1", "nch_inapp", "usr_1", "usr_1", "in_app", "站内", "站内消息中心", null,
                true, true, Instant.now(), Instant.now(), "0.3"
        );
        NotificationChannelDocument emailCh = new NotificationChannelDocument(
                "c2", "nch_email", "usr_1", "usr_1", "email", "邮箱", "al***@example.com",
                secretBox.encrypt("alice@example.com"), true, true, Instant.now(), Instant.now(), "0.3"
        );

        when(eventRepo.findByEventIdAndSafetyStatus("evt_1", "passed")).thenReturn(Optional.of(passedEvent));
        when(radarRepo.findByRadarIdAndUserId("rad_1", "usr_1")).thenReturn(Optional.of(radar));
        when(userRepo.findByUserId("usr_1")).thenReturn(Optional.of(user));
        when(channelRepo.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1")).thenReturn(List.of(inApp, emailCh));
        when(mailSender.send(any())).thenReturn(new MailSender.MailSendResult(true, "logged"));

        when(deliveryRepo.save(any(DeliveryLogDocument.class)))
                .thenAnswer(inv -> inv.getArgument(0))
                .thenAnswer(inv -> inv.getArgument(0))
                // Second delivery replay hits unique key violation
                .thenThrow(new DuplicateKeyException("uk_idempotency_key"))
                .thenThrow(new DuplicateKeyException("uk_idempotency_key"));

        String payload = objectMapper.writeValueAsString(new RadarMatchPayload(
                "rad_1", "usr_1", "evt_1", "business_industry", 0.86, List.of("核电"), "rm:usr_1:rad_1:evt_1"
        ));
        StreamEnvelope envelope = new StreamEnvelope(
                "evt_msg_1", "radar.matched", "0.3", Instant.now(), "tr_1", "worker-py", payload
        );

        // First delivery
        service.processMatchEnvelope(envelope);
        // Replay delivery
        service.processMatchEnvelope(envelope);

        ArgumentCaptor<DeliveryLogDocument> savedCaptor = ArgumentCaptor.forClass(DeliveryLogDocument.class);
        verify(deliveryRepo, times(4)).save(savedCaptor.capture());
        assertThat(savedCaptor.getAllValues().get(0).idempotencyKey()).isEqualTo("rm:usr_1:rad_1:evt_1:in_app:nch_inapp");
        assertThat(savedCaptor.getAllValues().get(1).idempotencyKey()).isEqualTo("rm:usr_1:rad_1:evt_1:email:nch_email");

        // Email was sent only ONCE (duplicate replay never re-sent email or double-charged webhook_pushes)
        verify(mailSender, times(1)).send(any());
        verify(quotaService, times(1)).consume("usr_1", "beta_free", QuotaMetric.WEBHOOK_PUSHES);
        verify(webhookClient, never()).sendText(any());

        // When idempotency keys already exist in delivery_logs, replay short-circuits before charging radar_matches
        when(deliveryRepo.existsByIdempotencyKey("rm:usr_1:rad_1:evt_1:in_app:nch_inapp")).thenReturn(true);
        when(deliveryRepo.existsByIdempotencyKey("rm:usr_1:rad_1:evt_1:email:nch_email")).thenReturn(true);
        service.processMatchEnvelope(envelope);
        verify(quotaService, times(2)).consume("usr_1", "beta_free", QuotaMetric.RADAR_MATCHES);
    }

    @Test
    void personalRssFiltersNonPassedEventsAndEscapesXml() {
        UserRepository userRepo = mock(UserRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);

        PersonalRssService rssService = new PersonalRssService(userRepo, deliveryRepo, eventRepo, PROPS);

        UserDocument user = new UserDocument(
                "u1", "usr_1", "usr_1", "alice@example.com", "Alice & <Co>", "hash", "user",
                "beta_free", List.of(), "tok_secret_123", "active", Instant.now(), Instant.now(), "0.3"
        );
        when(userRepo.findByRssToken("tok_secret_123")).thenReturn(Optional.of(user));
        when(deliveryRepo.findByUserIdAndStatusOrderByCreatedAtDesc(eq("usr_1"), eq("sent"), any(Pageable.class)))
                .thenReturn(List.of(
                        new DeliveryLogDocument(
                                "d1", "dlv_1", "k1", "usr_1", "rad_1", "雷达<1>", "evt_passed",
                                "Passed", "Lead", "ai_tech", "in_app", 0.9, List.of(), "sent",
                                null, 1, null, Instant.now(), Instant.now(), "0.3"
                        ),
                        new DeliveryLogDocument(
                                "d2", "dlv_2", "k2", "usr_1", "rad_1", "雷达<1>", "evt_blocked",
                                "Blocked Secret", "Lead", "ai_tech", "in_app", 0.9, List.of(), "sent",
                                null, 1, null, Instant.now(), Instant.now(), "0.3"
                        )
                ));

        EventDocument passed = new EventDocument(
                "e1", "evt_passed", "evt_passed", "ai_tech", "安全事件 <Test> & \"Quotes\"",
                "多家媒体披露进展 [A1-S1]，并与此前测试结果一致 [A2-S1, A3-S2]。", null,
                List.of(), List.of(), List.of(), List.of(), List.of("IT之家"), 1, 1,
                "passed", true, 80.0, Instant.now(), Instant.now(), "0.2"
        );
        EventDocument blocked = new EventDocument(
                "e2", "evt_blocked", "evt_blocked", "ai_tech", "SHOULD_NOT_APPEAR", "secret", null,
                List.of(), List.of(), List.of(), List.of(), List.of(), 1, 1,
                "blocked", false, 80.0, Instant.now(), Instant.now(), "0.2"
        );
        when(eventRepo.findByEventIdInAndSafetyStatus(any(), eq("passed")))
                .thenReturn(List.of(passed, blocked));

        String xml = rssService.renderPersonalRss("tok_secret_123");
        assertThat(xml).contains("<rss version=\"2.0\">");
        assertThat(xml).contains("安全事件 &lt;Test&gt; &amp; &quot;Quotes&quot;");
        assertThat(xml).contains("Alice &amp; &lt;Co&gt;");
        assertThat(xml).contains("<category>AI 与科技</category>");
        assertThat(xml).contains("多家媒体披露进展，并与此前测试结果一致。");
        assertThat(xml).doesNotContain("[A1-S1]");
        assertThat(xml).doesNotContain("[A2-S1");
        assertThat(xml).doesNotContain("安全审核通过");
        assertThat(xml).doesNotContain("SHOULD_NOT_APPEAR");
    }

    @Test
    void radarMatchDeliveryStripsInlineCitationsAndPolishesEmailCopy() throws Exception {
        EventRepository eventRepo = mock(EventRepository.class);
        RadarRuleRepository radarRepo = mock(RadarRuleRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        QuotaService quotaService = mock(QuotaService.class);
        WebhookClient webhookClient = mock(WebhookClient.class);
        MailSender mailSender = mock(MailSender.class);
        SecretBox secretBox = new SecretBox(PROPS);

        RadarMatchDeliveryService service = new RadarMatchDeliveryService(
                objectMapper, eventRepo, radarRepo, userRepo, channelRepo, deliveryRepo,
                mongoTemplate, quotaService, secretBox, webhookClient, mailSender, PROPS
        );

        EventDocument passedEvent = new EventDocument(
                "e1", "evt_clean", "evt_clean", "ai_tech", "开源推理引擎发布",
                "新版本降低显存占用 40% [A1-S1]，支持多卡并行 [A2-S1]。", null,
                List.of(), List.of(), List.of(), List.of(), List.of("IT之家"), 2, 2,
                "passed", true, 85.0, Instant.now(), Instant.now(), "0.2"
        );
        RadarRuleDocument radar = new RadarRuleDocument(
                "r1", "rad_ai", "usr_1", "usr_1", "AI 推理追踪", List.of("推理"), List.of(),
                "开源推理", List.of(), null, 0.62, true, null, Instant.now(), Instant.now(), "0.3"
        );
        UserDocument user = new UserDocument(
                "u1", "usr_1", "usr_1", "alice@example.com", "Alice", "hash", "user",
                "beta_free", List.of(), "tok", "active", Instant.now(), Instant.now(), "0.3"
        );
        NotificationChannelDocument emailCh = new NotificationChannelDocument(
                "c2", "nch_email", "usr_1", "usr_1", "email", "邮箱", "al***@example.com",
                secretBox.encrypt("alice@example.com"), true, true, Instant.now(), Instant.now(), "0.3"
        );

        when(eventRepo.findByEventIdAndSafetyStatus("evt_clean", "passed")).thenReturn(Optional.of(passedEvent));
        when(radarRepo.findByRadarIdAndUserId("rad_ai", "usr_1")).thenReturn(Optional.of(radar));
        when(userRepo.findByUserId("usr_1")).thenReturn(Optional.of(user));
        when(channelRepo.findByUserIdAndEnabledTrueOrderByCreatedAtAsc("usr_1")).thenReturn(List.of(emailCh));
        when(deliveryRepo.save(any(DeliveryLogDocument.class))).thenAnswer(inv -> inv.getArgument(0));
        when(mailSender.send(any())).thenReturn(new MailSender.MailSendResult(true, "测试邮件已通过 SMTP 发送"));

        String payload = objectMapper.writeValueAsString(new RadarMatchPayload(
                "rad_ai", "usr_1", "evt_clean", "ai_tech", 0.86, List.of("推理"), "rm:usr_1:rad_ai:evt_clean"
        ));
        service.processMatchEnvelope(new StreamEnvelope(
                "evt_msg_2", "radar.matched", "0.3", Instant.now(), "tr_2", "worker-py", payload
        ));

        ArgumentCaptor<MailSender.MailMessage> mailCaptor = ArgumentCaptor.forClass(MailSender.MailMessage.class);
        verify(mailSender).send(mailCaptor.capture());
        assertThat(mailCaptor.getValue().subject()).isEqualTo("【PulseHub 追踪进展】AI 推理追踪：开源推理引擎发布");
        assertThat(mailCaptor.getValue().textBody()).contains("【PulseHub 脉络智汇 · 追踪进展】");
        assertThat(mailCaptor.getValue().textBody()).contains("摘要：新版本降低显存占用 40%，支持多卡并行。");
        assertThat(mailCaptor.getValue().textBody()).doesNotContain("[A1-S1]");
        assertThat(mailCaptor.getValue().textBody()).doesNotContain("[A2-S1]");
    }

    @Test
    @SuppressWarnings("unchecked")
    void devLogMailSenderAndWebhookClientReturnLocalizedChineseMessages() throws Exception {
        DevLogMailSender devMail = new DevLogMailSender();
        MailSender.MailSendResult devResult = devMail.send(new MailSender.MailMessage(
                "alice@example.com", "测试", "内容"
        ));
        assertThat(devResult.delivered()).isTrue();
        assertThat(devResult.detail()).isEqualTo("本地演示模式：测试邮件已记录（当前未配置 SMTP）");
        assertThat(devResult.detail()).doesNotContain("DevLogMailSender");

        WebhookUrlValidator validator = new WebhookUrlValidator(PROPS);
        HttpClient mockHttp = mock(HttpClient.class);
        WebhookClient webhookClient = new WebhookClient(validator, objectMapper, mockHttp);
        String hookUrl = "https://open.feishu.cn/open-apis/bot/v2/hook/abc";

        HttpResponse<String> okResp = mock(HttpResponse.class);
        when(okResp.statusCode()).thenReturn(200);
        when(mockHttp.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(okResp);
        WebhookClient.WebhookSendResult okResult = webhookClient.sendText(
                new WebhookClient.WebhookSendCommand("feishu", hookUrl, "hello")
        );
        assertThat(okResult.delivered()).isTrue();
        assertThat(okResult.message()).isEqualTo("Webhook 推送成功");

        HttpResponse<String> errResp = mock(HttpResponse.class);
        when(errResp.statusCode()).thenReturn(502);
        when(mockHttp.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(errResp);
        WebhookClient.WebhookSendResult errResult = webhookClient.sendText(
                new WebhookClient.WebhookSendCommand("feishu", hookUrl, "hello")
        );
        assertThat(errResult.delivered()).isFalse();
        assertThat(errResult.message()).isEqualTo("Webhook 目标返回异常状态（HTTP 502）");

        when(mockHttp.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new IOException("Connection timed out"));
        WebhookClient.WebhookSendResult netResult = webhookClient.sendText(
                new WebhookClient.WebhookSendCommand("feishu", hookUrl, "hello")
        );
        assertThat(netResult.delivered()).isFalse();
        assertThat(netResult.message()).isEqualTo("Webhook 连接超时或网络不可达");
        assertThat(netResult.message()).doesNotContain("Connection timed out");
    }

    @Test
    void mailConfigurationSelectsDevLogByDefaultAndSmtpWhenConfigured() {
        MailConfiguration cfg = new MailConfiguration();
        assertThat(cfg.mailSender(PROPS)).isInstanceOf(DevLogMailSender.class);

        PulseHubProperties withSmtp = new PulseHubProperties(
                PROPS.version(), PROPS.env(), PROPS.nosqlMode(), PROPS.publicBaseUrl(), PROPS.webBaseUrl(),
                PROPS.corsAllowedOrigins(), PROPS.security(), PROPS.quotas(),
                PROPS.webhook(), new PulseHubProperties.SmtpProperties("smtp.example.com", 465, "u", "p", "a@b.c")
        );
        assertThat(cfg.mailSender(withSmtp)).isInstanceOf(SmtpMailSender.class);
    }

    @Test
    void inboxServiceFiltersExternalFailedAndRetriesWithCasAndFailClosedSafety() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        SecretBox secretBox = new SecretBox(PROPS);
        MailSender mailSender = mock(MailSender.class);
        WebhookClient webhookClient = mock(WebhookClient.class);
        SlidingWindowRateLimiter rateLimiter = mock(SlidingWindowRateLimiter.class);

        NotificationInboxService inboxService = new NotificationInboxService(
                mongoTemplate, deliveryRepo, eventRepo, channelRepo,
                secretBox, mailSender, webhookClient, rateLimiter, PROPS
        );

        DeliveryLogDocument failedEmail = new DeliveryLogDocument(
                "d1", "dlv_fail_1", "rm:usr_1:rad_1:evt_1:email:chn_email_1",
                "usr_1", "rad_1", "核电雷达", "evt_1", "核电突破", "摘要",
                "business_industry", "email", "chn_email_1",
                0.88, List.of("核电"), "failed", null, 1, "SMTP timeout", null, Instant.now(), "0.8"
        );

        when(mongoTemplate.count(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(1L);
        when(deliveryRepo.countByUserIdAndChannelTypeAndReadAtIsNull("usr_1", "in_app")).thenReturn(2L);
        when(mongoTemplate.find(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(List.of(failedEmail));
        when(eventRepo.findByEventIdInAndSafetyStatus(anyCollection(), eq("passed"))).thenReturn(List.of(
                new EventDocument(null, "evt_1", "evt_1", "business_industry", "核电突破", "摘要", null,
                        List.of(), List.of(), List.of(), List.of(), List.of(), 1, 1, "passed", true, 80.0,
                        Instant.now(), Instant.now(), "0.5")
        ));

        NotificationPageResponse page = inboxService.listNotifications(
                new NotificationQuery("usr_1", false, null, "external", "failed", 1, 20)
        );
        assertThat(page.unreadCount()).isEqualTo(2L);
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).channelType()).isEqualTo("email");
        assertThat(page.items().get(0).attemptCount()).isEqualTo(1);
        assertThat(page.items().get(0).errorMessage()).isEqualTo("SMTP timeout");

        // Max attempts reached -> rejected
        DeliveryLogDocument maxedOut = new DeliveryLogDocument(
                "d2", "dlv_max", "rm:k", "usr_1", "rad_1", "核电雷达", "evt_1", "核电突破", "摘要",
                "business_industry", "email", "chn_email_1",
                0.88, List.of(), "failed", null, 3, "err", null, Instant.now(), "0.8"
        );
        when(deliveryRepo.findByDeliveryIdAndUserId("dlv_max", "usr_1")).thenReturn(Optional.of(maxedOut));
        assertThatThrownBy(() -> inboxService.retryFailedDelivery("usr_1", "dlv_max"))
                .isInstanceOf(PulseHubException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.BAD_REQUEST);

        // Eligible retry -> CAS "failed" -> "retrying", fail-closed safety check, resend via MailSender -> "sent"
        DeliveryLogDocument retryingDoc = new DeliveryLogDocument(
                "d1", "dlv_fail_1", "rm:usr_1:rad_1:evt_1:email:chn_email_1",
                "usr_1", "rad_1", "核电雷达", "evt_1", "核电突破", "摘要",
                "business_industry", "email", "chn_email_1",
                0.88, List.of("核电"), "retrying", null, 2, "SMTP timeout", null, Instant.now(), "0.8"
        );
        DeliveryLogDocument sentDoc = new DeliveryLogDocument(
                "d1", "dlv_fail_1", "rm:usr_1:rad_1:evt_1:email:chn_email_1",
                "usr_1", "rad_1", "核电雷达", "evt_1", "核电突破", "摘要",
                "business_industry", "email", "chn_email_1",
                0.88, List.of("核电"), "sent", null, 2, null, Instant.now(), Instant.now(), "0.8"
        );
        when(deliveryRepo.findByDeliveryIdAndUserId("dlv_fail_1", "usr_1")).thenReturn(Optional.of(failedEmail));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(DeliveryLogDocument.class)))
                .thenReturn(retryingDoc)
                .thenReturn(sentDoc);
        when(eventRepo.findByEventIdAndSafetyStatus("evt_1", "passed")).thenReturn(Optional.of(
                new EventDocument(null, "evt_1", "evt_1", "business_industry", "核电突破", "摘要", null,
                        List.of(), List.of(), List.of(), List.of(), List.of(), 1, 1, "passed", true, 80.0,
                        Instant.now(), Instant.now(), "0.5")
        ));
        when(channelRepo.findByChannelConfigIdAndUserId("chn_email_1", "usr_1")).thenReturn(Optional.of(
                new NotificationChannelDocument("c1", "chn_email_1", "usr_1", "usr_1", "email", "邮箱",
                        "a***@example.com", secretBox.encrypt("alice@example.com"), true, true, Instant.now(), Instant.now(), "0.3")
        ));
        when(mailSender.send(any())).thenReturn(new MailSender.MailSendResult(true, "ok"));

        NotificationItemResponse retried = inboxService.retryFailedDelivery("usr_1", "dlv_fail_1");
        assertThat(retried.status()).isEqualTo("sent");
        assertThat(retried.attemptCount()).isEqualTo(2);
        assertThat(retried.errorMessage()).isNull();
        verify(mailSender).send(any());
    }

    @Test
    void inboxServiceIncludesOwnedReportAlertsAndBlocksUnownedOrUnsafeOnes() {
        MongoTemplate mongoTemplate = mock(MongoTemplate.class);
        DeliveryLogRepository deliveryRepo = mock(DeliveryLogRepository.class);
        EventRepository eventRepo = mock(EventRepository.class);
        IntelReportRepository reportRepo = mock(IntelReportRepository.class);
        NotificationChannelRepository channelRepo = mock(NotificationChannelRepository.class);
        SecretBox secretBox = new SecretBox(PROPS);
        MailSender mailSender = mock(MailSender.class);
        WebhookClient webhookClient = mock(WebhookClient.class);
        SlidingWindowRateLimiter rateLimiter = mock(SlidingWindowRateLimiter.class);

        NotificationInboxService inboxService = new NotificationInboxService(
                mongoTemplate, deliveryRepo, eventRepo, channelRepo,
                secretBox, mailSender, webhookClient, rateLimiter, PROPS,
                null, reportRepo
        );

        Instant now = Instant.now();
        DeliveryLogDocument readyOwned = new DeliveryLogDocument(
                "d1", "dlv_r1", "report_ready:rpt_owned:1", "usr_1", "", "AI 专题研报",
                "rpt_owned", "半导体产业链周报", "研报已生成完成。", "", "in_app", null,
                1.0, List.of(), "sent", null, 1, null, now, now, "1.0", "report_ready", null
        );
        DeliveryLogDocument failedUnowned = new DeliveryLogDocument(
                "d2", "dlv_r2", "report_failed:rpt_other:1", "usr_1", "", "AI 专题研报",
                "rpt_other", "他人研报标题", "不应泄露。", "", "in_app", null,
                1.0, List.of(), "sent", null, 1, null, now, now, "1.0", "report_failed", null
        );
        DeliveryLogDocument readyUnsafe = new DeliveryLogDocument(
                "d3", "dlv_r3", "report_ready:rpt_unsafe:1", "usr_1", "", "AI 专题研报",
                "rpt_unsafe", "法轮功邪教宣称", "违规内容", "", "in_app", null,
                1.0, List.of(), "sent", null, 1, null, now, now, "1.0", "report_ready", null
        );

        when(mongoTemplate.count(any(Query.class), eq(DeliveryLogDocument.class))).thenReturn(3L);
        when(deliveryRepo.countByUserIdAndChannelTypeAndReadAtIsNull("usr_1", "in_app")).thenReturn(3L);
        when(mongoTemplate.find(any(Query.class), eq(DeliveryLogDocument.class)))
                .thenReturn(List.of(readyOwned, failedUnowned, readyUnsafe));

        IntelReportDocument ownedDoc = new IntelReportDocument(
                "m1", "rpt_owned", "usr_1", "ws_1", "半导体产业链周报", "weekly_brief", "events", null,
                List.of("evt_1"), null, "摘要", List.of(), List.of(), List.of(), null,
                "deepseek-chat", 100, 200, 300, 0.001, 0.007, now, now, "1.0",
                "completed", null, null, null, "2026-12-23", false
        );
        IntelReportDocument unsafeDoc = new IntelReportDocument(
                "m2", "rpt_unsafe", "usr_1", "ws_1", "违规研报", "weekly_brief", "events", null,
                List.of("evt_1"), null, "摘要", List.of(), List.of(), List.of(), null,
                "deepseek-chat", 100, 200, 300, 0.001, 0.007, now, now, "1.0",
                "completed", null, null, null, "2026-12-23", false
        );
        when(reportRepo.findByReportIdInAndUserId(anyCollection(), eq("usr_1")))
                .thenReturn(List.of(ownedDoc, unsafeDoc));

        NotificationPageResponse page = inboxService.listNotifications(
                new NotificationQuery("usr_1", false, null, "in_app", null, 1, 20)
        );
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).deliveryId()).isEqualTo("dlv_r1");
        assertThat(page.items().get(0).eventId()).isEqualTo("rpt_owned");
        assertThat(page.items().get(0).alertType()).isEqualTo("report_ready");
        verify(eventRepo, never()).findByEventIdInAndSafetyStatus(anyCollection(), any());
    }
}
