package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportBulletPointDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportCitationDto;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportDetailResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportSectionDto;
import com.pulsehub.api.api.dto.KeyMetricDto;
import com.pulsehub.api.api.dto.SourceMosaicDto;
import com.pulsehub.api.api.dto.TimelineNodeDto;
import com.pulsehub.api.common.EditorialTextUtils;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Pure zero-dependency Markdown renderer for objective multi-source event briefs.
 */
@Component
public class MarkdownBriefRenderer {

    private static final DateTimeFormatter SHANGHAI_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm '(UTC+8)'").withZone(ZoneId.of("Asia/Shanghai"));
    private static final Pattern INLINE_CITE_BLOCK = Pattern.compile(
            "\\[\\s*(A\\d+-S\\d+(?:\\s*[,，、;；\\s]\\s*A\\d+-S\\d+)*)\\s*\\]"
    );
    private static final Pattern SINGLE_CITE_ID = Pattern.compile("A\\d+-S\\d+");

    public String render(EventDetailResponse detail) {
        Map<String, IndexedCitation> citeMap = indexCitations(detail.citations());

        StringBuilder md = new StringBuilder();
        md.append("# ").append(safeText(detail.title())).append("\n\n");

        md.append("- **频道**：").append(EditorialTextUtils.channelDisplayName(detail.channelKey())).append("\n");
        md.append("- **综述状态**：").append(EditorialTextUtils.summaryStatusDisplayName(detail.summaryStatus())).append("\n");
        md.append("- **信源覆盖**：").append(detail.distinctSources())
                .append(" 个独立信源 / ").append(detail.articleCount()).append(" 篇报道");
        if (detail.sourceNames() != null && !detail.sourceNames().isEmpty()) {
            md.append("（").append(String.join("、", detail.sourceNames())).append("）");
        }
        md.append("\n");
        if (detail.updatedAt() != null) {
            md.append("- **更新时间**：").append(SHANGHAI_FMT.format(detail.updatedAt())).append("\n");
        }
        md.append("\n");

        md.append("## 客观导语\n\n");
        if (detail.summaryLead() != null && !detail.summaryLead().isBlank()) {
            md.append(replaceInlineCitations(detail.summaryLead().trim(), citeMap)).append("\n\n");
        } else {
            md.append("_多源综述尚未就绪（当前状态：")
                    .append(EditorialTextUtils.summaryStatusDisplayName(detail.summaryStatus()))
                    .append("）。_\n\n");
        }

        appendKeyMetrics(md, detail.keyMetrics(), citeMap);
        appendSourceMosaic(md, detail.sourceMosaic(), citeMap);
        appendTimeline(md, detail.timeline(), citeMap);
        appendCitations(md, citeMap);

        md.append("---\n");
        md.append("_由 PulseHub 脉络智汇生成 · 基于公开多源报道整理并附原文出处，仅供参考，不构成投资建议。_\n");
        return md.toString();
    }

    public String renderReport(ReportDetailResponse report) {
        List<CitationDto> mappedCitations = report.citations() == null
                ? List.of()
                : report.citations().stream()
                        .map(c -> new CitationDto(
                                c.citeId(), c.articleId(), c.url(), c.sourceName(), c.title(), c.verbatimQuote(), c.eventId()))
                        .toList();
        Map<String, IndexedCitation> citeMap = indexCitations(mappedCitations);

        StringBuilder md = new StringBuilder();
        md.append("# ").append(safeText(report.title())).append("\n\n");
        String templateLabel = (report.templateName() != null && !report.templateName().isBlank())
                ? report.templateName().trim()
                : reportTemplateLabel(report.templateType());
        md.append("- **模板类型**：").append(templateLabel).append("\n");
        md.append("- **关联事件数**：").append(report.sourceEventIds() != null ? report.sourceEventIds().size() : 0).append("\n");
        if (report.updatedAt() != null) {
            md.append("- **更新时间**：").append(SHANGHAI_FMT.format(report.updatedAt())).append("\n");
        }
        md.append("\n");

        if (report.redactedEventCount() > 0 && report.redactedNotice() != null && !report.redactedNotice().isBlank()) {
            md.append("> **合规提示**：").append(report.redactedNotice().trim()).append("\n\n");
        }

        md.append("## 执行摘要\n\n");
        md.append(replaceInlineCitations(safeText(report.executiveSummary()), citeMap)).append("\n\n");

        if (report.sections() != null && !report.sections().isEmpty()) {
            for (ReportSectionDto section : report.sections()) {
                if (section == null) {
                    continue;
                }
                md.append("## ").append(safeText(section.heading())).append("\n\n");
                if (section.content() != null && !section.content().isBlank()) {
                    md.append(replaceInlineCitations(section.content().trim(), citeMap)).append("\n\n");
                }
                if (section.bulletPoints() != null && !section.bulletPoints().isEmpty()) {
                    for (ReportBulletPointDto bullet : section.bulletPoints()) {
                        if (bullet == null || bullet.text() == null || bullet.text().isBlank()) {
                            continue;
                        }
                        StringBuilder line = new StringBuilder("- ")
                                .append(replaceInlineCitations(bullet.text().trim(), citeMap));
                        appendCiteLinkIfMissing(line, bullet.citeId(), citeMap);
                        md.append(line).append("\n");
                    }
                    md.append("\n");
                }
            }
        }

        if (report.keyTakeaways() != null && !report.keyTakeaways().isEmpty()) {
            md.append("## 核心要点\n\n");
            for (ReportBulletPointDto takeaway : report.keyTakeaways()) {
                if (takeaway == null || takeaway.text() == null || takeaway.text().isBlank()) {
                    continue;
                }
                StringBuilder line = new StringBuilder("- ")
                        .append(replaceInlineCitations(takeaway.text().trim(), citeMap));
                appendCiteLinkIfMissing(line, takeaway.citeId(), citeMap);
                md.append(line).append("\n");
            }
            md.append("\n");
        }

        if (report.userNotes() != null && !report.userNotes().isBlank()) {
            md.append("## 个人批注\n\n");
            md.append(replaceInlineCitations(report.userNotes().trim(), citeMap)).append("\n\n");
        }

        appendCitations(md, citeMap);

        md.append("---\n");
        md.append("_由 PulseHub 脉络智汇生成 · 基于公开多源报道整理并附原文出处，仅供参考，不构成投资建议。_\n");
        return md.toString();
    }

    private static String reportTemplateLabel(String templateType) {
        if (templateType == null) {
            return "专题研报";
        }
        return switch (templateType) {
            case "weekly_brief" -> "行业周报";
            case "competitor_watch" -> "竞品动态监测";
            case "event_retrospective" -> "热点事件复盘";
            case "policy_compliance" -> "政策合规简报";
            default -> "专题研报";
        };
    }

    private static Map<String, IndexedCitation> indexCitations(List<CitationDto> citations) {
        Map<String, IndexedCitation> citeMap = new LinkedHashMap<>();
        if (citations == null || citations.isEmpty()) {
            return citeMap;
        }
        int seq = 1;
        for (CitationDto citation : citations) {
            if (citation == null) {
                continue;
            }
            String citeId = safeText(citation.citeId());
            if (citeId.isEmpty() || citeMap.containsKey(citeId)) {
                continue;
            }
            citeMap.put(citeId, new IndexedCitation(seq++, citation));
        }
        return citeMap;
    }

    private static void appendKeyMetrics(
            StringBuilder md,
            List<KeyMetricDto> metrics,
            Map<String, IndexedCitation> citeMap
    ) {
        if (metrics == null || metrics.isEmpty()) {
            return;
        }
        md.append("## 关键数据指标\n\n");
        for (KeyMetricDto metric : metrics) {
            StringBuilder line = new StringBuilder();
            line.append("- **").append(safeText(metric.label())).append("**：")
                    .append(replaceInlineCitations(safeText(metric.value()), citeMap));
            if (metric.context() != null && !metric.context().isBlank()) {
                line.append("（").append(replaceInlineCitations(metric.context().trim(), citeMap)).append("）");
            }
            appendCiteLinkIfMissing(line, metric.citeId(), citeMap);
            md.append(line).append("\n");
        }
        md.append("\n");
    }

    private static void appendSourceMosaic(
            StringBuilder md,
            List<SourceMosaicDto> mosaic,
            Map<String, IndexedCitation> citeMap
    ) {
        if (mosaic == null || mosaic.isEmpty()) {
            return;
        }
        md.append("## 多源互补拼图\n\n");
        for (SourceMosaicDto item : mosaic) {
            StringBuilder line = new StringBuilder();
            line.append("- **").append(safeText(item.sourceName())).append("**：")
                    .append(replaceInlineCitations(safeText(item.angle()), citeMap));
            appendCiteLinkIfMissing(line, item.citeId(), citeMap);
            md.append(line).append("\n");
        }
        md.append("\n");
    }

    private static void appendTimeline(
            StringBuilder md,
            List<TimelineNodeDto> timeline,
            Map<String, IndexedCitation> citeMap
    ) {
        if (timeline == null || timeline.isEmpty()) {
            return;
        }
        md.append("## 溯源时间线\n\n");
        for (TimelineNodeDto node : timeline) {
            String ts = node.ts() != null ? SHANGHAI_FMT.format(node.ts()) : "-";
            StringBuilder line = new StringBuilder();
            line.append("- `").append(ts).append("` **[").append(safeText(node.nodeType())).append("]** ")
                    .append(replaceInlineCitations(safeText(node.fact()), citeMap));
            appendCiteLinkIfMissing(line, node.citeId(), citeMap);
            md.append(line).append("\n");
        }
        md.append("\n");
    }

    private static void appendCitations(StringBuilder md, Map<String, IndexedCitation> citeMap) {
        if (citeMap.isEmpty()) {
            return;
        }
        md.append("## 参考来源\n\n");
        for (IndexedCitation indexed : citeMap.values()) {
            CitationDto citation = indexed.citation();
            String sourceName = safeText(citation.sourceName());
            String title = safeText(citation.title());
            String url = safeText(citation.url());

            md.append(indexed.index()).append(". ");
            if (!sourceName.isEmpty()) {
                md.append("**").append(sourceName).append("**");
                if (!title.isEmpty() || !url.isEmpty()) {
                    md.append(" — ");
                }
            }
            if (!url.isEmpty()) {
                String linkText = title.isEmpty() ? url : title;
                md.append("[").append(linkText).append("](").append(url).append(")");
            } else if (!title.isEmpty()) {
                md.append(title);
            }
            md.append("\n");
            if (citation.verbatimQuote() != null && !citation.verbatimQuote().isBlank()) {
                md.append("   > ").append(citation.verbatimQuote().trim()).append("\n");
            }
            md.append("\n");
        }
    }

    private static void appendCiteLinkIfMissing(
            StringBuilder line,
            String citeId,
            Map<String, IndexedCitation> citeMap
    ) {
        String link = formatCitationLink(citeId, citeMap);
        if (link.isEmpty()) {
            return;
        }
        if (!line.toString().endsWith(link)) {
            line.append(" ").append(link);
        }
    }

    private static String replaceInlineCitations(String text, Map<String, IndexedCitation> citeMap) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        Matcher matcher = INLINE_CITE_BLOCK.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String inner = matcher.group(1);
            Matcher idMatcher = SINGLE_CITE_ID.matcher(inner);
            List<String> links = new ArrayList<>();
            while (idMatcher.find()) {
                String link = formatCitationLink(idMatcher.group(), citeMap);
                if (!link.isEmpty() && !links.contains(link)) {
                    links.add(link);
                }
            }
            String replacement = String.join(" ", links);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString()
                .replaceAll("[ \\t]+([。！？，；：、])", "$1")
                .replaceAll("[ \\t]{2,}", " ")
                .trim();
    }

    private static String formatCitationLink(String citeId, Map<String, IndexedCitation> citeMap) {
        String key = safeText(citeId);
        if (key.isEmpty()) {
            return "";
        }
        IndexedCitation indexed = citeMap.get(key);
        if (indexed == null) {
            return "";
        }
        String url = safeText(indexed.citation().url());
        if (!url.isEmpty()) {
            return "[" + indexed.index() + "](" + url + ")";
        }
        return "[" + indexed.index() + "]";
    }

    private static String safeText(String text) {
        return text == null ? "" : text.trim();
    }

    private record IndexedCitation(int index, CitationDto citation) {
    }
}
