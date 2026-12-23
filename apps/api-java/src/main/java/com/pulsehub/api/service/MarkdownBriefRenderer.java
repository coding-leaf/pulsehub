package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CitationDto;
import com.pulsehub.api.api.dto.EventDetailResponse;
import com.pulsehub.api.api.dto.IntelReportDtos.ReportBulletPointDto;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Pure zero-dependency Markdown renderer for objective multi-source event briefs and reports.
 */
@Component
public class MarkdownBriefRenderer {

    private static final DateTimeFormatter SHANGHAI_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm '(UTC+8)'").withZone(ZoneId.of("Asia/Shanghai"));
    private static final Pattern LINE_BREAKS = Pattern.compile("\\r\\n|\\r|\\n");

    public String render(EventDetailResponse detail) {
        CitationIndex citeIndex = indexCitations(detail.citations());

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
            md.append(replaceInlineCitations(detail.summaryLead().trim(), citeIndex)).append("\n\n");
        } else {
            md.append("_多源综述尚未就绪（当前状态：")
                    .append(EditorialTextUtils.summaryStatusDisplayName(detail.summaryStatus()))
                    .append("）。_\n\n");
        }

        appendKeyMetrics(md, detail.keyMetrics(), citeIndex);
        appendSourceMosaic(md, detail.sourceMosaic(), citeIndex);
        appendTimeline(md, detail.timeline(), citeIndex);
        appendCitations(md, citeIndex);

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
        CitationIndex citeIndex = indexCitations(mappedCitations);

        StringBuilder md = new StringBuilder();
        md.append("# ").append(safeText(report.title())).append("\n\n");
        String templateLabel = EditorialTextUtils.reportTemplateDisplayName(
                report.templateType(), report.templateName());
        md.append("- **模板类型**：").append(templateLabel).append("\n");
        md.append("- **关联事件数**：").append(report.sourceEventIds() != null ? report.sourceEventIds().size() : 0).append("\n");
        if (!citeIndex.articles().isEmpty()) {
            md.append("- **参考来源数**：").append(citeIndex.articles().size()).append(" 篇\n");
        }
        if (report.focusNote() != null && !report.focusNote().isBlank()) {
            String cleanFocus = singleLine(replaceInlineCitations(report.focusNote().trim(), citeIndex));
            if (!cleanFocus.isEmpty()) {
                md.append("- **关注重点**：").append(cleanFocus).append("\n");
            }
        }
        if (report.updatedAt() != null) {
            md.append("- **更新时间**：").append(SHANGHAI_FMT.format(report.updatedAt())).append("\n");
        }
        md.append("\n");

        if (report.redactedEventCount() > 0 && report.redactedNotice() != null && !report.redactedNotice().isBlank()) {
            md.append(formatBlockquote("", report.redactedNotice().trim())).append("\n");
        }

        md.append("## 执行摘要\n\n");
        md.append(replaceInlineCitations(safeText(report.executiveSummary()), citeIndex)).append("\n\n");

        if (report.sections() != null && !report.sections().isEmpty()) {
            for (ReportSectionDto section : report.sections()) {
                if (section == null) {
                    continue;
                }
                md.append("## ").append(safeText(section.heading())).append("\n\n");
                if (section.content() != null && !section.content().isBlank()) {
                    md.append(replaceInlineCitations(section.content().trim(), citeIndex)).append("\n\n");
                }
                if (section.bulletPoints() != null && !section.bulletPoints().isEmpty()) {
                    for (ReportBulletPointDto bullet : section.bulletPoints()) {
                        if (bullet == null || bullet.text() == null || bullet.text().isBlank()) {
                            continue;
                        }
                        StringBuilder line = new StringBuilder("- ")
                                .append(replaceInlineCitations(bullet.text().trim(), citeIndex));
                        appendCiteLinkIfMissing(line, bullet.citeId(), citeIndex);
                        md.append(line).append("\n");
                    }
                    md.append("\n");
                }
            }
        }

        if (report.keyTakeaways() != null && !report.keyTakeaways().isEmpty()) {
            md.append("## 核心结论与观察点\n\n");
            for (ReportBulletPointDto takeaway : report.keyTakeaways()) {
                if (takeaway == null || takeaway.text() == null || takeaway.text().isBlank()) {
                    continue;
                }
                StringBuilder line = new StringBuilder("- ")
                        .append(replaceInlineCitations(takeaway.text().trim(), citeIndex));
                appendCiteLinkIfMissing(line, takeaway.citeId(), citeIndex);
                md.append(line).append("\n");
            }
            md.append("\n");
        }

        if (report.userNotes() != null && !report.userNotes().isBlank()) {
            md.append("## 研究批注\n\n");
            md.append(replaceInlineCitations(report.userNotes().trim(), citeIndex)).append("\n\n");
        }

        appendCitations(md, citeIndex);

        md.append("---\n");
        md.append("_由 PulseHub 脉络智汇生成 · 基于公开多源报道整理并附原文出处，仅供参考，不构成投资建议。_\n");
        return md.toString();
    }

    private static CitationIndex indexCitations(List<CitationDto> citations) {
        Map<String, IndexedArticle> byCiteId = new LinkedHashMap<>();
        Map<String, IndexedArticle> byArticleKey = new LinkedHashMap<>();
        List<IndexedArticle> articles = new ArrayList<>();
        if (citations == null || citations.isEmpty()) {
            return new CitationIndex(byCiteId, articles);
        }
        int seq = 1;
        for (CitationDto citation : citations) {
            if (citation == null) {
                continue;
            }
            String citeId = safeText(citation.citeId());
            if (citeId.isEmpty()) {
                continue;
            }
            String normalizedCiteId = citeId.toUpperCase(Locale.ROOT);
            if (byCiteId.containsKey(normalizedCiteId)) {
                continue;
            }
            String articleKey = resolveArticleKey(citation, normalizedCiteId);
            IndexedArticle article = byArticleKey.get(articleKey);
            if (article == null) {
                String safeUrl = sanitizeSafeUrl(citation.url());
                article = new IndexedArticle(
                        seq++,
                        safeText(citation.sourceName()),
                        safeText(citation.title()),
                        safeUrl,
                        new ArrayList<>()
                );
                byArticleKey.put(articleKey, article);
                articles.add(article);
            } else {
                article.mergeMetadata(citation.sourceName(), citation.title(), citation.url());
            }
            String quote = safeText(citation.verbatimQuote());
            if (!quote.isEmpty() && !article.quotes().contains(quote)) {
                article.quotes().add(quote);
            }
            byCiteId.put(normalizedCiteId, article);
        }
        return new CitationIndex(byCiteId, articles);
    }

    private static String resolveArticleKey(CitationDto citation, String normalizedCiteId) {
        String articleId = safeText(citation.articleId());
        if (!articleId.isEmpty()) {
            return "art:" + articleId;
        }
        String normalizedUrl = normalizeUrlForKey(citation.url());
        if (!normalizedUrl.isEmpty()) {
            return "url:" + normalizedUrl;
        }
        return "cite:" + normalizedCiteId;
    }

    private static String normalizeUrlForKey(String rawUrl) {
        String url = safeText(rawUrl);
        if (url.isEmpty()) {
            return "";
        }
        int hashIdx = url.indexOf('#');
        if (hashIdx >= 0) {
            url = url.substring(0, hashIdx);
        }
        int schemeSep = url.indexOf("://");
        if (schemeSep > 0) {
            String scheme = url.substring(0, schemeSep).toLowerCase(Locale.ROOT);
            int restStart = schemeSep + 3;
            int pathStart = url.indexOf('/', restStart);
            if (pathStart < 0) {
                return scheme + "://" + url.substring(restStart).toLowerCase(Locale.ROOT);
            }
            String host = url.substring(restStart, pathStart).toLowerCase(Locale.ROOT);
            String rest = url.substring(pathStart);
            if ("/".equals(rest)) {
                rest = "";
            }
            return scheme + "://" + host + rest;
        }
        return url;
    }

    private static void appendKeyMetrics(
            StringBuilder md,
            List<KeyMetricDto> metrics,
            CitationIndex citeIndex
    ) {
        if (metrics == null || metrics.isEmpty()) {
            return;
        }
        md.append("## 关键数据指标\n\n");
        for (KeyMetricDto metric : metrics) {
            StringBuilder line = new StringBuilder();
            line.append("- **").append(safeText(metric.label())).append("**：")
                    .append(replaceInlineCitations(safeText(metric.value()), citeIndex));
            if (metric.context() != null && !metric.context().isBlank()) {
                line.append("（").append(replaceInlineCitations(metric.context().trim(), citeIndex)).append("）");
            }
            appendCiteLinkIfMissing(line, metric.citeId(), citeIndex);
            md.append(line).append("\n");
        }
        md.append("\n");
    }

    private static void appendSourceMosaic(
            StringBuilder md,
            List<SourceMosaicDto> mosaic,
            CitationIndex citeIndex
    ) {
        if (mosaic == null || mosaic.isEmpty()) {
            return;
        }
        md.append("## 多源互补拼图\n\n");
        for (SourceMosaicDto item : mosaic) {
            StringBuilder line = new StringBuilder();
            line.append("- **").append(safeText(item.sourceName())).append("**：")
                    .append(replaceInlineCitations(safeText(item.angle()), citeIndex));
            appendCiteLinkIfMissing(line, item.citeId(), citeIndex);
            md.append(line).append("\n");
        }
        md.append("\n");
    }

    private static void appendTimeline(
            StringBuilder md,
            List<TimelineNodeDto> timeline,
            CitationIndex citeIndex
    ) {
        if (timeline == null || timeline.isEmpty()) {
            return;
        }
        md.append("## 溯源时间线\n\n");
        for (TimelineNodeDto node : timeline) {
            String ts = node.ts() != null ? SHANGHAI_FMT.format(node.ts()) : "-";
            StringBuilder line = new StringBuilder();
            line.append("- `").append(ts).append("` **[").append(safeText(node.nodeType())).append("]** ")
                    .append(replaceInlineCitations(safeText(node.fact()), citeIndex));
            appendCiteLinkIfMissing(line, node.citeId(), citeIndex);
            md.append(line).append("\n");
        }
        md.append("\n");
    }

    private static void appendCitations(StringBuilder md, CitationIndex citeIndex) {
        if (citeIndex.articles().isEmpty()) {
            return;
        }
        md.append("## 参考来源\n\n");
        for (IndexedArticle article : citeIndex.articles()) {
            String sourceName = singleLine(article.sourceName());
            String title = singleLine(article.title());
            String url = article.url();

            md.append(article.index()).append(". ");
            if (!sourceName.isEmpty()) {
                md.append("**").append(sourceName).append("**");
                if (!title.isEmpty() || !url.isEmpty()) {
                    md.append(" — ");
                }
            }
            if (!url.isEmpty()) {
                String linkText = escapeMarkdownLinkText(title.isEmpty() ? url : title);
                md.append("[").append(linkText).append("](").append(escapeMarkdownUrl(url)).append(")");
            } else if (!title.isEmpty()) {
                md.append(title);
            }
            md.append("\n");
            for (String quote : article.quotes()) {
                md.append(formatBlockquote("   ", quote));
            }
            md.append("\n");
        }
    }

    private static void appendCiteLinkIfMissing(
            StringBuilder line,
            String rawCiteId,
            CitationIndex citeIndex
    ) {
        String key = safeText(rawCiteId);
        if (key.isEmpty()) {
            return;
        }
        List<IndexedArticle> resolved = resolveArticlesFromCiteText(key, citeIndex);
        if (resolved.isEmpty()) {
            return;
        }
        String current = line.toString();
        for (IndexedArticle article : resolved) {
            String link = formatCitationLink(article);
            if (!containsCitationLink(current, article, link)) {
                line.append(" ").append(link);
                current = line.toString();
            }
        }
    }

    private static List<IndexedArticle> resolveArticlesFromCiteText(String text, CitationIndex citeIndex) {
        List<IndexedArticle> resolved = new ArrayList<>();
        Set<Integer> seenIndices = new LinkedHashSet<>();
        Matcher idMatcher = EditorialTextUtils.SINGLE_CITE_ID_PATTERN.matcher(text);
        while (idMatcher.find()) {
            IndexedArticle article = citeIndex.byCiteId().get(idMatcher.group().toUpperCase(Locale.ROOT));
            if (article != null && seenIndices.add(article.index())) {
                resolved.add(article);
            }
        }
        return resolved;
    }

    private static boolean containsCitationLink(String text, IndexedArticle article, String formattedLink) {
        if (text.contains(formattedLink)) {
            return true;
        }
        String plainMarker = "[" + article.index() + "]";
        return text.contains(plainMarker + "(") || text.contains(plainMarker);
    }

    private static String replaceInlineCitations(String text, CitationIndex citeIndex) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        Matcher matcher = EditorialTextUtils.CITE_BLOCK_PATTERN.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String inner = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
            List<IndexedArticle> resolved = resolveArticlesFromCiteText(inner, citeIndex);
            List<String> links = new ArrayList<>(resolved.size());
            for (IndexedArticle article : resolved) {
                links.add(formatCitationLink(article));
            }
            String replacement = String.join(" ", links);
            if (!replacement.isEmpty() && matcher.start() > 0) {
                char prev = text.charAt(matcher.start() - 1);
                if (!Character.isWhitespace(prev) && "([（《「『【".indexOf(prev) < 0) {
                    replacement = " " + replacement;
                }
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        String cleaned = EditorialTextUtils.BARE_CITE_PAREN_PATTERN.matcher(sb.toString()).replaceAll("");
        cleaned = EditorialTextUtils.SPACE_BEFORE_CJK_PUNCT.matcher(cleaned).replaceAll("$1");
        return cleaned.replaceAll("[ \\t]{2,}", " ").trim();
    }

    private static String formatCitationLink(IndexedArticle article) {
        String url = article.url();
        if (!url.isEmpty()) {
            return "[" + article.index() + "](" + escapeMarkdownUrl(url) + ")";
        }
        return "[" + article.index() + "]";
    }

    private static String formatBlockquote(String indent, String text) {
        String[] lines = LINE_BREAKS.split(text, -1);
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            sb.append(indent).append("> ").append(line).append("\n");
        }
        return sb.toString();
    }

    private static String sanitizeSafeUrl(String rawUrl) {
        String trimmed = safeText(rawUrl);
        return EditorialTextUtils.isSafeHttpUrl(trimmed) ? trimmed : "";
    }

    private static String escapeMarkdownLinkText(String text) {
        return singleLine(text)
                .replace("\\", "\\\\")
                .replace("[", "\\[")
                .replace("]", "\\]");
    }

    private static String escapeMarkdownUrl(String url) {
        return safeText(url)
                .replace(" ", "%20")
                .replace("(", "%28")
                .replace(")", "%29");
    }

    private static String singleLine(String text) {
        return LINE_BREAKS.matcher(safeText(text)).replaceAll(" ").replaceAll("[ \\t]{2,}", " ").trim();
    }

    private static String safeText(String text) {
        return text == null ? "" : text.trim();
    }

    private record CitationIndex(Map<String, IndexedArticle> byCiteId, List<IndexedArticle> articles) {
    }

    private static final class IndexedArticle {
        private final int index;
        private String sourceName;
        private String title;
        private String url;
        private final List<String> quotes;

        private IndexedArticle(int index, String sourceName, String title, String url, List<String> quotes) {
            this.index = index;
            this.sourceName = sourceName;
            this.title = title;
            this.url = url;
            this.quotes = quotes;
        }

        private void mergeMetadata(String nextSourceName, String nextTitle, String nextRawUrl) {
            if (this.sourceName.isEmpty() && nextSourceName != null && !nextSourceName.isBlank()) {
                this.sourceName = nextSourceName.trim();
            }
            if (this.title.isEmpty() && nextTitle != null && !nextTitle.isBlank()) {
                this.title = nextTitle.trim();
            }
            if (this.url.isEmpty()) {
                this.url = sanitizeSafeUrl(nextRawUrl);
            }
        }

        private int index() {
            return index;
        }

        private String sourceName() {
            return sourceName;
        }

        private String title() {
            return title;
        }

        private String url() {
            return url;
        }

        private List<String> quotes() {
            return quotes;
        }
    }
}
