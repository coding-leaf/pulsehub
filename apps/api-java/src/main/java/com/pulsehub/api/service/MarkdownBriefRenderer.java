package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.KeyMetricDto;
import com.pulsehub.api.api.dto.SourceMosaicDto;
import com.pulsehub.api.api.dto.TimelineNodeDto;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Pure zero-dependency Markdown renderer for objective multi-source event briefs.
 */
@Component
public class MarkdownBriefRenderer {

    private static final DateTimeFormatter ISO_UTC = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC);

    public String render(EventDetailResponse detail) {
        StringBuilder md = new StringBuilder();
        md.append("# ").append(safeText(detail.title())).append("\n\n");

        md.append("- **频道**：`").append(safeText(detail.channelKey())).append("`\n");
        md.append("- **综述状态**：`").append(safeText(detail.summaryStatus())).append("`\n");
        md.append("- **信源覆盖**：").append(detail.distinctSources())
                .append(" 个独立信源 / ").append(detail.articleCount()).append(" 篇报道");
        if (detail.sourceNames() != null && !detail.sourceNames().isEmpty()) {
            md.append("（").append(String.join("、", detail.sourceNames())).append("）");
        }
        md.append("\n");
        if (detail.updatedAt() != null) {
            md.append("- **更新时间**：").append(ISO_UTC.format(detail.updatedAt())).append("\n");
        }
        md.append("\n");

        md.append("## 客观导语\n\n");
        if (detail.summaryLead() != null && !detail.summaryLead().isBlank()) {
            md.append(detail.summaryLead().trim()).append("\n\n");
        } else {
            md.append("_多源综述尚未就绪（当前状态：`").append(safeText(detail.summaryStatus())).append("`）。_\n\n");
        }

        appendKeyMetrics(md, detail.keyMetrics());
        appendSourceMosaic(md, detail.sourceMosaic());
        appendTimeline(md, detail.timeline());
        appendCitations(md, detail.citations());

        md.append("---\n");
        md.append("_PulseHub 客观多源脉冲简报 · 仅汇总公开事实与原始引文，不构成任何证券投资建议或个股推荐。_\n");
        return md.toString();
    }

    private static void appendKeyMetrics(StringBuilder md, List<KeyMetricDto> metrics) {
        if (metrics == null || metrics.isEmpty()) {
            return;
        }
        md.append("## 关键数据指标\n\n");
        for (KeyMetricDto metric : metrics) {
            md.append("- **").append(safeText(metric.label())).append("**：")
                    .append(safeText(metric.value()));
            if (metric.context() != null && !metric.context().isBlank()) {
                md.append("（").append(metric.context().trim()).append("）");
            }
            if (metric.citeId() != null && !metric.citeId().isBlank()) {
                md.append(" [").append(metric.citeId()).append("]");
            }
            md.append("\n");
        }
        md.append("\n");
    }

    private static void appendSourceMosaic(StringBuilder md, List<SourceMosaicDto> mosaic) {
        if (mosaic == null || mosaic.isEmpty()) {
            return;
        }
        md.append("## 多源互补拼图\n\n");
        for (SourceMosaicDto item : mosaic) {
            md.append("- **").append(safeText(item.sourceName())).append("**：")
                    .append(safeText(item.angle()));
            if (item.citeId() != null && !item.citeId().isBlank()) {
                md.append(" [").append(item.citeId()).append("]");
            }
            md.append("\n");
        }
        md.append("\n");
    }

    private static void appendTimeline(StringBuilder md, List<TimelineNodeDto> timeline) {
        if (timeline == null || timeline.isEmpty()) {
            return;
        }
        md.append("## 溯源时间线\n\n");
        for (TimelineNodeDto node : timeline) {
            String ts = node.ts() != null ? ISO_UTC.format(node.ts()) : "-";
            md.append("- `").append(ts).append("` **[").append(safeText(node.nodeType())).append("]** ")
                    .append(safeText(node.fact()));
            if (node.citeId() != null && !node.citeId().isBlank()) {
                md.append(" [").append(node.citeId()).append("]");
            }
            md.append("\n");
        }
        md.append("\n");
    }

    private static void appendCitations(StringBuilder md, List<CitationDto> citations) {
        if (citations == null || citations.isEmpty()) {
            return;
        }
        md.append("## 原始信源与引文\n\n");
        for (CitationDto citation : citations) {
            md.append("### [").append(safeText(citation.citeId())).append("] ")
                    .append(safeText(citation.sourceName())).append(" — ")
                    .append("[").append(safeText(citation.title())).append("](")
                    .append(safeText(citation.url())).append(")\n\n");
            if (citation.verbatimQuote() != null && !citation.verbatimQuote().isBlank()) {
                md.append("> ").append(citation.verbatimQuote().trim()).append("\n\n");
            }
        }
    }

    private static String safeText(String text) {
        return text == null ? "" : text.trim();
    }
}
