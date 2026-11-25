package com.pulsehub.api.api;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.api.dto.ChannelResponse;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.service.ChannelService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = ChannelController.class)
@Import({GlobalExceptionHandler.class, WebConfig.class})
class ChannelControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ChannelService channelService;

    @Test
    void listChannelsReturnsOrderedSnakeCaseEnvelope() throws Exception {
        when(channelService.listEnabledChannels()).thenReturn(List.of(
                new ChannelResponse("ai_tech", "AI 与科技", "人工智能与前沿技术", 1, true),
                new ChannelResponse("business_industry", "商业与产业", "企业动态与产业趋势", 2, true)
        ));

        mockMvc.perform(get("/api/v1/channels"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.trace_id").isNotEmpty())
                .andExpect(jsonPath("$.data[0].channel_key").value("ai_tech"))
                .andExpect(jsonPath("$.data[0].display_name").value("AI 与科技"))
                .andExpect(jsonPath("$.data[0].sort_order").value(1))
                .andExpect(jsonPath("$.data[0].enabled").value(true))
                .andExpect(jsonPath("$.data[1].channel_key").value("business_industry"));
    }
}
