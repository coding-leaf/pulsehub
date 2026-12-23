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
    void rendersFullMarkdownWithChineseLabelsShanghaiTimeAndClickableCitationLinks() {
        EventDetailResponse detail = new EventDetailResponse(
                "evt_01",
                "evt_01",
                "ai_tech",
                "开源多语言嵌入模型发布",
                "多家科技媒体披露新一代 1024 维开源向量模型进展 [A1-S1, A2-S1]，并同步公布本地推理基准 [A9-S9]。",
                null,
                "ready",
                2,
                2,
                List.of("IT之家", "量子位"),
                86.5,
                List.of(new KeyMetricDto("向量维度", "1024 维", "默认稠密向量 [A1-S1]", "A1-S1")),
                List.of(new SourceMosaicDto("ithome", "IT之家", "披露本地部署硬件门槛", "A2-S1")),
                List.of(new TimelineNodeDto(
                        Instant.parse("2026-11-25T08:00:00Z"),
                        "首发",
                        "公开模型权重 [A1-S1]。",
                        "A1-S1"
                )),
                List.of(
                        new CitationDto(
                                "A1-S1",
                                "art_1",
                                "https://www.ithome.com/0/800/001.htm",
                                "IT之家",
                                "新一代开源多语言嵌入模型发布",
                                "该开源模型默认输出 1024 维稠密向量。",
                                "evt_01"
                        ),
                        new CitationDto(
                                "A2-S1",
                                "art_2",
                                "",
                                "量子位",
                                "本地推理基准测试",
                                "单卡即可运行 1024 维向量推理。"
                        )
                ),
                Instant.parse("2026-11-25T08:00:00Z"),
                Instant.parse("2026-11-25T10:30:00Z")
        );

        String md = renderer.render(detail);

        assertThat(md).contains("# 开源多语言嵌入模型发布");
        assertThat(md).contains("- **频道**：AI 与科技");
        assertThat(md).contains("- **综述状态**：已就绪");
        assertThat(md).contains("- **更新时间**：2026-11-25 18:30 (UTC+8)");
        assertThat(md).contains("`2026-11-25 16:00 (UTC+8)`");
        assertThat(md).contains("## 客观导语");
        assertThat(md).contains("## 关键数据指标");
        assertThat(md).contains("## 多源互补拼图");
        assertThat(md).contains("## 溯源时间线");
        assertThat(md).contains("## 参考来源");
        assertThat(md).contains("[1](https://www.ithome.com/0/800/001.htm)");
        assertThat(md).contains("[2]");
        assertThat(md).contains("1. **IT之家** — [新一代开源多语言嵌入模型发布](https://www.ithome.com/0/800/001.htm)");
        assertThat(md).contains("2. **量子位** — 本地推理基准测试");
        assertThat(md).contains("> 该开源模型默认输出 1024 维稠密向量。");
        assertThat(md).doesNotContain("[A1-S1]");
        assertThat(md).doesNotContain("[A2-S1]");
        assertThat(md).doesNotContain("[A9-S9]");
        assertThat(md).doesNotContain("`ai_tech`");
        assertThat(md).doesNotContain("`ready`");
        assertThat(md).doesNotContain("2026-11-25T10:30:00Z");
    }

    @Test
    void rendersFallbackNoteWithLocalizedChannelAndStatusWhenSummaryNotReady() {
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
        assertThat(md).contains("- **频道**：政策与宏观");
        assertThat(md).contains("- **综述状态**：待整理");
        assertThat(md).contains("多源综述尚未就绪（当前状态：待整理）");
        assertThat(md).doesNotContain("`pending`");
        assertThat(md).doesNotContain("`policy_macro`");
    }

    @Test
    void renderReportPrefersCustomTemplateNameOverBuiltInLabel() {
        com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse customReport =
                new com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse(
                        "rpt_c1", "芯片供应链周报", "custom", "events", null, List.of("evt_1"),
                        "重点关注代工产能与良率", "摘要内容", List.of(), List.of(), List.of(), null,
                        "deepseek-chat", 100, 50, 150, 0.001, 0.007, 0, null,
                        "completed", null, null,
                        Instant.parse("2026-12-24T01:00:00Z"),
                        Instant.parse("2026-12-24T01:00:00Z"),
                        "tpl_1", "我的半导体观察框架", "scheduled"
                );
        String md = renderer.renderReport(customReport);
        assertThat(md).contains("- **模板类型**：我的半导体观察框架");
        assertThat(md).contains("- **关注重点**：重点关注代工产能与良率");
    }

    @Test
    void renderReportGroupsSameArticleDeduplicatesLinksFixesTrailingAndHardensSecurity() {
        com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse report =
                new com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse(
                        "rpt_g1",
                        "AI 推理框架观察",
                        "weekly_brief",
                        "events",
                        null,
                        List.of("evt_1", "evt_2"),
                        "聚焦开源生态 [A1-S1]",
                        "多项测试显示推理成本下降 [A1-S1, A1-S2]，同时社区发布新工具【A2-S1 / A3-S1】。（A1、A2）",
                        List.of(new com.pulsehub.api.api.dto.IntelReportDtos.ReportSectionDto(
                                "技术进展",
                                "核心结论如下。",
                                List.of(
                                        new com.pulsehub.api.api.dto.IntelReportDtos.ReportBulletPointDto(
                                                "显存占用降低 40% [A1-S1]。", "A1-S1", "evt_1"
                                        ),
                                        new com.pulsehub.api.api.dto.IntelReportDtos.ReportBulletPointDto(
                                                "跨框架对比基准已公开 [A1-S2]。", "[A1-S1, A2-S1]", "evt_1"
                                        )
                                )
                        )),
                        List.of(new com.pulsehub.api.api.dto.IntelReportDtos.ReportBulletPointDto(
                                "企业端部署门槛进一步降低。", "【A1-S2、A3-S1】", "evt_1"
                        )),
                        List.of(
                                new com.pulsehub.api.api.dto.IntelReportDtos.ReportCitationDto(
                                        "A1-S1", "art_1", "evt_1",
                                        "https://example.com/wiki/Model_(v2)",
                                        "科技日报",
                                        "开源模型 [2026] 进展",
                                        "第一行原文摘录\n第二行补充说明"
                                ),
                                new com.pulsehub.api.api.dto.IntelReportDtos.ReportCitationDto(
                                        "A1-S2", "art_1", "evt_1",
                                        "https://example.com/wiki/Model_(v2)",
                                        "科技日报",
                                        "开源模型 [2026] 进展",
                                        "同一篇文章的第二条摘录。"
                                ),
                                new com.pulsehub.api.api.dto.IntelReportDtos.ReportCitationDto(
                                        "A2-S1", "", "evt_2",
                                        "https://Example.COM/post/",
                                        "行业周刊",
                                        "基准测试报道",
                                        "社区发布了完整评测。"
                                ),
                                new com.pulsehub.api.api.dto.IntelReportDtos.ReportCitationDto(
                                        "A3-S1", "art_3", "evt_2",
                                        "javascript:alert(1)",
                                        "安全提醒",
                                        "恶意协议测试",
                                        "不应生成可点击链接。"
                                )
                        ),
                        "需持续跟踪下季度迭代节奏（A1-S1）。",
                        "deepseek-chat", 200, 100, 300, 0.002, 0.014, 0, null,
                        "completed", null, null,
                        Instant.parse("2026-12-24T01:00:00Z"),
                        Instant.parse("2026-12-24T01:00:00Z"),
                        null, null, "manual"
                );

        String md = renderer.renderReport(report);

        // Unified labels and headings
        assertThat(md).contains("- **模板类型**：行业周报");
        assertThat(md).contains("- **参考来源数**：3 篇");
        assertThat(md).contains("## 核心结论与观察点");
        assertThat(md).contains("## 研究批注");
        assertThat(md).doesNotContain("## 核心要点");
        assertThat(md).doesNotContain("## 个人批注");

        // Same-article inline dedup + full-width/slash + bare ref stripping
        String url1Escaped = "https://example.com/wiki/Model_%28v2%29";
        assertThat(md).contains("多项测试显示推理成本下降 [1](" + url1Escaped + ")，同时社区发布新工具 [2](https://Example.COM/post/) [3]。");
        assertThat(md).doesNotContain("（A1");
        assertThat(md).doesNotContain("A1-S1");
        assertThat(md).doesNotContain("A1-S2");
        assertThat(md).doesNotContain("A2-S1");
        assertThat(md).doesNotContain("A3-S1");
        assertThat(md).doesNotContain("【");

        // appendCiteLinkIfMissing does NOT duplicate after Chinese punctuation, and handles grouped cite_id
        assertThat(md).contains("- 显存占用降低 40% [1](" + url1Escaped + ")。\n");
        assertThat(md).doesNotContain("[1](" + url1Escaped + ")。 [1](");
        assertThat(md).contains("- 跨框架对比基准已公开 [1](" + url1Escaped + ")。 [2](https://Example.COM/post/)\n");
        assertThat(md).contains("- 企业端部署门槛进一步降低。 [1](" + url1Escaped + ") [3]\n");

        // Compact article-grouped reference list with escaped text/url, neutralized javascript:, multiline blockquote
        assertThat(md).contains("1. **科技日报** — [开源模型 \\[2026\\] 进展](" + url1Escaped + ")");
        assertThat(md).contains("   > 第一行原文摘录\n   > 第二行补充说明\n   > 同一篇文章的第二条摘录。\n");
        assertThat(md).contains("2. **行业周刊** — [基准测试报道](https://Example.COM/post/)");
        assertThat(md).contains("3. **安全提醒** — 恶意协议测试");
        assertThat(md).doesNotContain("javascript:");
        assertThat(md).doesNotContain("4. ");
    }
}
