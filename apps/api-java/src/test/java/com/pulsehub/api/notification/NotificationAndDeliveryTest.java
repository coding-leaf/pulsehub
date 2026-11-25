package com.pulsehub.api.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.RadarMatchPayload;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.security.SecretBox;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.MongoTemplate;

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
                "e1", "evt_passed", "evt_passed", "ai_tech", "安全事件 <Test> & \"Quotes\"", "客观导语", null,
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
        assertThat(xml).doesNotContain("SHOULD_NOT_APPEAR");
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
}
