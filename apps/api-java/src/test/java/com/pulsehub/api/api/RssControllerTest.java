package com.pulsehub.api.api;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.GlobalExceptionHandler;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.WebConfig;
import com.pulsehub.api.notification.PersonalRssService;
import com.pulsehub.api.ratelimit.RateLimitPolicies;
import com.pulsehub.api.ratelimit.SlidingWindowRateLimiter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = RssController.class)
@Import({GlobalExceptionHandler.class, WebConfig.class})
class RssControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PersonalRssService personalRssService;

    @MockitoBean
    private SlidingWindowRateLimiter rateLimiter;

    @Test
    void personalRssChecksRateLimitAndReturnsXmlWhenAllowed() throws Exception {
        when(personalRssService.renderPersonalRss("tok_valid"))
                .thenReturn("<?xml version=\"1.0\" encoding=\"UTF-8\"?><rss version=\"2.0\"></rss>");

        mockMvc.perform(get("/api/v1/rss/tok_valid.xml")
                        .header("X-Real-IP", "198.51.100.7"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<rss version=\"2.0\">")));

        verify(rateLimiter).checkAllowed(eq(RateLimitPolicies.PERSONAL_RSS), eq("198.51.100.7"));
    }

    @Test
    void personalRssReturns429WhenRateLimited() throws Exception {
        doThrow(new PulseHubException(ErrorCode.RATE_LIMITED, "rate limit exceeded for personal_rss"))
                .when(rateLimiter)
                .checkAllowed(eq(RateLimitPolicies.PERSONAL_RSS), eq("198.51.100.8"));

        mockMvc.perform(get("/api/v1/rss/tok_valid.xml")
                        .header("X-Real-IP", "198.51.100.8"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));

        verify(personalRssService, never()).renderPersonalRss(any());
    }
}
