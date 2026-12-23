package com.pulsehub.api.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EditorialTextUtilsTest {

    @Test
    void reportTemplateDisplayNameMapsCanonicalLabelsAndPrefersCustomName() {
        assertThat(EditorialTextUtils.reportTemplateDisplayName("weekly_brief", null)).isEqualTo("行业周报");
        assertThat(EditorialTextUtils.reportTemplateDisplayName("competitor_watch", " ")).isEqualTo("竞品动态监测");
        assertThat(EditorialTextUtils.reportTemplateDisplayName("event_retrospective", null)).isEqualTo("热点事件复盘");
        assertThat(EditorialTextUtils.reportTemplateDisplayName("policy_compliance", null)).isEqualTo("政策合规简报");
        assertThat(EditorialTextUtils.reportTemplateDisplayName("custom", null)).isEqualTo("自定义模板");
        assertThat(EditorialTextUtils.reportTemplateDisplayName("custom", " 半导体跟踪框架 ")).isEqualTo("半导体跟踪框架");
        assertThat(EditorialTextUtils.reportTemplateDisplayName("weekly_brief", "自定义覆盖名")).isEqualTo("自定义覆盖名");
        assertThat(EditorialTextUtils.reportTemplateDisplayName("unknown_type", null)).isEqualTo("专题研报");
        assertThat(EditorialTextUtils.reportTemplateDisplayName(null, null)).isEqualTo("专题研报");
    }

    @Test
    void stripInlineCitationsHandlesAsciiFullWidthSlashAndBareParentheses() {
        String raw = "多家机构披露营收增长 [A1-S1, A2-S2] ，模型吞吐提升【A3-S1、A4-S2 / A5-S1】。"
                + "另有来源（A1）及(A2、A3)与（A1-S1, A2-S3）提及同一趋势 [A6-S1] 》";
        String cleaned = EditorialTextUtils.stripInlineCitations(raw);

        assertThat(cleaned)
                .isEqualTo("多家机构披露营收增长，模型吞吐提升。另有来源及与提及同一趋势》")
                .doesNotContain("A1")
                .doesNotContain("A2")
                .doesNotContain("A3")
                .doesNotContain("A4")
                .doesNotContain("A5")
                .doesNotContain("A6");
    }

    @Test
    void smartTruncatePrefersSentenceEndingWithoutTrailingEllipsis() {
        String text = "多家科技媒体披露新一代开源模型显存占用降低 35% [A1-S1]。后续还将公布更多端侧基准测试数据与适配计划。";
        String result = EditorialTextUtils.smartTruncate(text, 30);

        assertThat(result).isEqualTo("多家科技媒体披露新一代开源模型显存占用降低 35%。");
        assertThat(result).doesNotEndWith("…");
        assertThat(result).doesNotContain("[A1-S1]");
    }

    @Test
    void smartTruncateHandlesSemicolonAndClauseBoundariesAndProtectsNumbers() {
        String semi = "第一季度营收同比增长 18%；第二季度产能利用率继续攀升并拓展海外市场。";
        assertThat(EditorialTextUtils.smartTruncate(semi, 20))
                .isEqualTo("第一季度营收同比增长 18%…");

        String formattedNumber = "本季度累计交付量达 1,234,567 台，同比增长显著";
        String numCut = EditorialTextUtils.smartTruncate(formattedNumber, 20);
        assertThat(numCut).doesNotContain("1…").doesNotContain("1,234…");
        assertThat(numCut).endsWith("…");
        assertThat(numCut.length()).isLessThanOrEqualTo(20);

        String clause = "开源框架支持量化部署，显著降低中小企业推理成本并提升响应速度";
        assertThat(EditorialTextUtils.smartTruncate(clause, 18))
                .isEqualTo("开源框架支持量化部署…");
    }

    @Test
    void smartTruncateAvoidsSplittingAsciiWordsAndDecimals() {
        String ascii = "Enterprise platform optimizes latency 12345.6789 milliseconds across clusters";
        String cut = EditorialTextUtils.smartTruncate(ascii, 44);
        assertThat(cut).endsWith("…");
        assertThat(cut.length()).isLessThanOrEqualTo(44);
        assertThat(cut).doesNotContain("12345.6");

        assertThat(EditorialTextUtils.smartTruncate("短文本 [A1-S1]。", 50)).isEqualTo("短文本。");
        assertThat(EditorialTextUtils.smartTruncate("   ", 20)).isEmpty();
        assertThat(EditorialTextUtils.smartTruncate("hello", 0)).isEmpty();
    }

    @Test
    void isSafeHttpUrlOnlyAcceptsValidHttpAndHttpsSchemes() {
        assertThat(EditorialTextUtils.isSafeHttpUrl("https://www.example.com/a/b?c=1")).isTrue();
        assertThat(EditorialTextUtils.isSafeHttpUrl("HTTP://example.com")).isTrue();
        assertThat(EditorialTextUtils.isSafeHttpUrl("  https://example.com/path  ")).isTrue();

        assertThat(EditorialTextUtils.isSafeHttpUrl("javascript:alert(1)")).isFalse();
        assertThat(EditorialTextUtils.isSafeHttpUrl("data:text/html,<script>alert(1)</script>")).isFalse();
        assertThat(EditorialTextUtils.isSafeHttpUrl("vbscript:msgbox(1)")).isFalse();
        assertThat(EditorialTextUtils.isSafeHttpUrl("file:///etc/passwd")).isFalse();
        assertThat(EditorialTextUtils.isSafeHttpUrl("https://")).isFalse();
        assertThat(EditorialTextUtils.isSafeHttpUrl("https:///path")).isFalse();
        assertThat(EditorialTextUtils.isSafeHttpUrl("https://example.com/a b")).isFalse();
        assertThat(EditorialTextUtils.isSafeHttpUrl("https://example.com/a\nb")).isFalse();
        assertThat(EditorialTextUtils.isSafeHttpUrl("")).isFalse();
        assertThat(EditorialTextUtils.isSafeHttpUrl(null)).isFalse();
    }
}
