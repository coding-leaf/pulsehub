package com.pulsehub.api.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.KeyMetricDto;
import com.pulsehub.api.api.dto.SourceMosaicDto;
import com.pulsehub.api.api.dto.TimelineNodeDto;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarkdownBriefRendererTest {

    private final MarkdownBriefRenderer renderer = new MarkdownBriefRenderer();

    @Test
    void rendersFullMarkdownWithCitationsAndVerbatimQuotes() {
        EventDetailResponse detail = new EventDetailResponse(
                "evt_01",
                "evt_01",
                "ai_tech",
                "开源多语言嵌入模型发布",
                "多家科技媒体披露新一代 1024 维开源向量模型进展。",
                null,
                "ready",
                2,
                2,
                List.of("IT之家", "量子位"),
                86.5,
                List.of(new KeyMetricDto("向量维度", "1024 维", "默认稠密向量", "A1-S1")),
                List.of(new SourceMosaicDto("ithome", "IT之家", "披露本地部署硬件门槛", "A1-S1")),
                List.of(new TimelineNodeDto(Instant.parse("2026-11-25T08:00:00Z"), "首发", "公开模型权重。", "A1-S1")),
                List.of(new CitationDto(
                        "A1-S1",
                        "art_1",
                        "https://www.ithome.com/0/800/001.htm",
                        "IT之家",
                        "新一代开源多语言嵌入模型发布",
                        "该开源模型默认输出 1024 维稠密向量。"
                )),
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T10:30:00Z")
        );

        String md = renderer.render(detail);

        assertThat(md).contains("# 开源多语言嵌入模型发布");
        assertThat(md).contains("## 客观导语");
        assertThat(md).contains("## 关键数据指标");
        assertThat(md).contains("## 多源互补拼图");
        assertThat(md).contains("## 溯源时间线");
        assertThat(md).contains("[A1-S1]");
        assertThat(md).contains("[新一代开源多语言嵌入模型发布](https://www.ithome.com/0/800/001.htm)");
        assertThat(md).contains("> 该开源模型默认输出 1024 维稠密向量。");
    }

    @Test
    void rendersFallbackNoteWhenSummaryNotReady() {
        EventDetailResponse pending = new EventDetailResponse(
                "evt_02",
                "evt_02",
                "policy_macro",
                "待综述政策热点",
                null,
                null,
                "pending",
                1,
                1,
                List.of("东方财富"),
                50.0,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T09:00:00Z")
        );

        String md = renderer.render(pending);

        assertThat(md).contains("# 待综述政策热点");
        assertThat(md).contains("多源综述尚未就绪");
        assertThat(md).contains("`pending`");
    }
}
