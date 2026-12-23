package com.pulsehub.api.api;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.ChannelDigestNowResponse;
import com.pulsehub.api.api.dto.ChannelTestResponse;
import com.pulsehub.api.api.dto.NotificationChannelResponse;
import com.pulsehub.api.api.dto.NotificationItemResponse;
import com.pulsehub.api.api.dto.NotificationPageResponse;
import com.pulsehub.api.api.dto.NotificationQuery;
import com.pulsehub.api.api.dto.RadarDigestDeliverResponse;
import com.pulsehub.api.api.dto.RadarDigestResponse;
import com.pulsehub.api.api.dto.RadarResponse;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.notification.ChannelDigestSchedulerService;
import com.pulsehub.api.notification.NotificationChannelService;
import com.pulsehub.api.notification.NotificationInboxService;
import com.pulsehub.api.notification.PersonalRssService;
import com.pulsehub.api.security.AuthInterceptor;
import com.pulsehub.api.security.AuthenticatedUser;
import com.pulsehub.api.security.JwtTokenProvider;
import com.pulsehub.api.service.RadarService;
import com.pulsehub.api.service.RadarWorkspaceService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = {
        RadarController.class,
        NotificationChannelController.class,
        NotificationController.class,
        RssController.class
})
@Import({
        GlobalExceptionHandler.class,
        WebConfig.class,
        AuthInterceptor.class,
        JwtTokenProvider.class
})
class RadarAndNotificationControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private RadarService radarService;

    @MockitoBean
    private RadarWorkspaceService radarWorkspaceService;

    @MockitoBean
    private NotificationChannelService channelService;

    @MockitoBean
    private ChannelDigestSchedulerService channelDigestSchedulerService;

    @MockitoBean
    private NotificationInboxService inboxService;

    @MockitoBean
    private PersonalRssService personalRssService;

    @Test
    void radarCrudAndNotificationsAndRssWorkCorrectly() throws Exception {
        String token = jwtTokenProvider.issueToken(
                new AuthenticatedUser("usr_001", "alice@example.com", "user", "beta_free")
        );

        RadarResponse radar = new RadarResponse(
                "rad_001", "核电雷达", "关注核电项目", List.of("核电"), List.of("中广核"),
                List.of("business_industry"), 0.62, true, null, Instant.now(), Instant.now()
        );
        when(radarService.createRadar(any(), any())).thenReturn(radar);

        mockMvc.perform(post("/api/v1/radars")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"核电雷达","semantic_query":"关注核电项目","keywords":["核电"],"entities":["中广核"],"channel_keys":["business_industry"],"min_match_score":0.62,"enabled":true}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.radar_id").value("rad_001"))
                .andExpect(jsonPath("$.data.min_match_score").value(0.62))
                .andExpect(jsonPath("$.data.report_schedule_enabled").value(false))
                .andExpect(jsonPath("$.data.report_schedule_frequency").value("weekly_monday"))
                .andExpect(jsonPath("$.data.report_schedule_time").value("09:00"))
                .andExpect(jsonPath("$.data.report_schedule_template_type").value("weekly_brief"))
                .andExpect(jsonPath("$.data.report_schedule_notify_external").value(false));

        when(channelService.createChannel(eq("usr_001"), any())).thenReturn(
                new NotificationChannelResponse(
                        "nch_1", "feishu", "飞书群", "https://open.feishu.cn/.../****9a2f", true, false, Instant.now()
                )
        );
        mockMvc.perform(post("/api/v1/notification-channels")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"channel_type":"feishu","label":"飞书群","target":"https://open.feishu.cn/open-apis/bot/v2/hook/abc9a2f","enabled":true}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.target_masked").value("https://open.feishu.cn/.../****9a2f"));

        doThrow(new PulseHubException(ErrorCode.BAD_REQUEST, "built-in in_app channel cannot be deleted"))
                .when(channelService).deleteChannel("usr_001", "nch_inapp");
        mockMvc.perform(delete("/api/v1/notification-channels/nch_inapp")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        when(channelService.testChannel(any(), eq("nch_1")))
                .thenReturn(new ChannelTestResponse("nch_1", "feishu", true, "webhook delivered"));
        mockMvc.perform(post("/api/v1/notification-channels/nch_1/test")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.delivered").value(true));

        when(channelDigestSchedulerService.sendDigestNow(any(), eq("nch_1")))
                .thenReturn(new ChannelDigestNowResponse(true, 3, 2, "汇总已发送（覆盖 2 个雷达、3 条事件）"));
        mockMvc.perform(post("/api/v1/notification-channels/nch_1/digest-now")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.delivered").value(true))
                .andExpect(jsonPath("$.data.event_count").value(3))
                .andExpect(jsonPath("$.data.radar_count").value(2));

        when(inboxService.listNotifications(new NotificationQuery("usr_001", true, "rad_001", 1, 20)))
                .thenReturn(new NotificationPageResponse(
                        1, 20, 1L, 1L,
                        List.of(new NotificationItemResponse(
                                "dlv_1", "rad_001", "核电雷达", "evt_1", "核电新进展", "客观导语",
                                "business_industry", 0.88, List.of("核电"), "sent", false, null, Instant.now()
                        ))
                ));
        mockMvc.perform(get("/api/v1/notifications")
                        .header("Authorization", "Bearer " + token)
                        .param("unread_only", "true")
                        .param("radar_id", "rad_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unread_count").value(1))
                .andExpect(jsonPath("$.data.items[0].delivery_id").value("dlv_1"))
                .andExpect(jsonPath("$.data.items[0].is_read").value(false));

        mockMvc.perform(post("/api/v1/notifications/dlv_1/read")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        verify(inboxService).markRead("usr_001", "dlv_1");

        when(personalRssService.renderPersonalRss("tok_valid"))
                .thenReturn("<?xml version=\"1.0\" encoding=\"UTF-8\"?><rss version=\"2.0\"><channel></channel></rss>");
        mockMvc.perform(get("/api/v1/rss/tok_valid.xml"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("application/rss+xml")))
                .andExpect(content().string(containsString("<rss version=\"2.0\">")));

        when(personalRssService.renderPersonalRss("tok_bad"))
                .thenThrow(new PulseHubException(ErrorCode.NOT_FOUND, "rss feed not found"));
        mockMvc.perform(get("/api/v1/rss/tok_bad.xml"))
                .andExpect(status().isNotFound());

        when(radarWorkspaceService.deliverDigestForUser(any(), eq("rad_001")))
                .thenReturn(new RadarDigestDeliverResponse(
                        1, 0,
                        new RadarDigestResponse("dig_1", "摘要", List.of(), List.of(), 1, List.of("evt_1"), false, Instant.now())
                ));
        mockMvc.perform(post("/api/v1/radars/rad_001/digest/deliver")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.delivered_channels").value(1))
                .andExpect(jsonPath("$.data.skipped_channels").value(0));

        when(inboxService.retryFailedDelivery("usr_001", "dlv_fail"))
                .thenReturn(new NotificationItemResponse(
                        "dlv_fail", "rad_001", "核电雷达", "evt_1", "核电新进展", "客观导语",
                        "business_industry", "email", 0.88, List.of("核电"), "sent", 2, null, false, null, Instant.now()
                ));
        mockMvc.perform(post("/api/v1/notifications/dlv_fail/retry")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("sent"))
                .andExpect(jsonPath("$.data.channel_type").value("email"))
                .andExpect(jsonPath("$.data.attempt_count").value(2));
    }
}
