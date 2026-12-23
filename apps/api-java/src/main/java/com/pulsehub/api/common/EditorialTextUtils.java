package com.pulsehub.api.common;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared reader-facing editorial copy helpers for Markdown exports, RSS feeds,
 * and email/webhook notifications.
 */
public final class EditorialTextUtils {

    public static final Pattern CITE_BLOCK_PATTERN = Pattern.compile(
            "\\[\\s*(A\\d+-S\\d+(?:\\s*[,，、;；/\\s]\\s*A\\d+-S\\d+)*)\\s*\\]"
                    + "|【\\s*(A\\d+-S\\d+(?:\\s*[,，、;；/\\s]\\s*A\\d+-S\\d+)*)\\s*】"
    );
    public static final Pattern SINGLE_CITE_ID_PATTERN = Pattern.compile("A\\d+-S\\d+");
    public static final Pattern BARE_CITE_PAREN_PATTERN = Pattern.compile(
            "\\(\\s*A\\d+(?:-S\\d+)?(?:\\s*[,，、;；/\\s]\\s*A\\d+(?:-S\\d+)?)*\\s*\\)"
                    + "|（\\s*A\\d+(?:-S\\d+)?(?:\\s*[,，、;；/\\s]\\s*A\\d+(?:-S\\d+)?)*\\s*）"
    );
    public static final Pattern SPACE_BEFORE_CJK_PUNCT = Pattern.compile(
            "[ \\t]+([。！？，；：、）》」』])"
    );

    private static final Pattern INLINE_CITE_BLOCK = Pattern.compile(
            "[ \\t]*(?:\\[\\s*A\\d+-S\\d+(?:\\s*[,，、;；/\\s]\\s*A\\d+-S\\d+)*\\s*\\]"
                    + "|【\\s*A\\d+-S\\d+(?:\\s*[,，、;；/\\s]\\s*A\\d+-S\\d+)*\\s*】)"
    );
    private static final Pattern BARE_ARTICLE_REF = Pattern.compile(
            "[ \\t]*(?:\\(\\s*A\\d+(?:-S\\d+)?(?:\\s*[,，、;；/\\s]\\s*A\\d+(?:-S\\d+)?)*\\s*\\)"
                    + "|（\\s*A\\d+(?:-S\\d+)?(?:\\s*[,，、;；/\\s]\\s*A\\d+(?:-S\\d+)?)*\\s*）)"
    );
    private static final Pattern MULTI_HORIZONTAL_SPACE = Pattern.compile("[ \\t]{2,}");
    private static final Pattern TRAILING_CONNECTORS = Pattern.compile("[\\s,，、;；:：—–\\-·]+$");
    private static final Pattern COLLAPSE_WHITESPACE = Pattern.compile("\\s+");
    private static final String TERMINAL_SENTENCE_PUNCT = "。！？!?…";
    private static final String SOFT_SENTENCE_PUNCT = "；;";
    private static final String CLAUSE_BOUNDARY_CHARS = "，、, ";

    private EditorialTextUtils() {
    }

    /**
     * Maps report template_type values to canonical Chinese display names,
     * preferring a non-blank custom template name when provided.
     */
    public static String reportTemplateDisplayName(String templateType, String customTemplateName) {
        if (customTemplateName != null && !customTemplateName.isBlank()) {
            return customTemplateName.trim();
        }
        if (templateType == null || templateType.isBlank()) {
            return "专题研报";
        }
        String normalized = templateType.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "weekly_brief" -> "行业周报";
            case "competitor_watch" -> "竞品动态监测";
            case "event_retrospective" -> "热点事件复盘";
            case "policy_compliance" -> "政策合规简报";
            case "custom" -> "自定义模板";
            default -> "专题研报";
        };
    }

    /**
     * Validates that a URL is an explicit {@code http://} or {@code https://} URL
     * without embedded whitespace or control characters.
     */
    public static boolean isSafeHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String trimmed = url.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch <= 0x20 || ch == 0x7F) {
                return false;
            }
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int schemeLen;
        if (lower.startsWith("http://")) {
            schemeLen = 7;
        } else if (lower.startsWith("https://")) {
            schemeLen = 8;
        } else {
            return false;
        }
        if (trimmed.length() <= schemeLen) {
            return false;
        }
        char firstHostChar = trimmed.charAt(schemeLen);
        return firstHostChar != '/' && firstHostChar != '?' && firstHostChar != '#';
    }

    /**
     * Maps internal channel_key values (both short and seed forms) to Chinese editorial labels.
     */
    public static String channelDisplayName(String channelKey) {
        if (channelKey == null || channelKey.isBlank()) {
            return "未分类";
        }
        String normalized = channelKey.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "ai_tech" -> "AI 与科技";
            case "business", "business_industry" -> "商业与产业";
            case "policy_macro" -> "政策与宏观";
            case "global", "global_pulse" -> "全球动态";
            case "general", "general_hot" -> "综合热点";
            default -> channelKey.trim();
        };
    }

    /**
     * Maps internal summary_status enum values to human-readable Chinese labels.
     */
    public static String summaryStatusDisplayName(String summaryStatus) {
        if (summaryStatus == null || summaryStatus.isBlank()) {
            return "待整理";
        }
        String normalized = summaryStatus.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "ready" -> "已就绪";
            case "generating" -> "生成中";
            case "pending" -> "待整理";
            case "failed" -> "生成失败";
            case "blocked" -> "暂不可用";
            default -> summaryStatus.trim();
        };
    }

    /**
     * Strips machine citation tags like {@code [A1-S1]}, {@code 【A1-S1、A2-S2】},
     * and stray bare refs like {@code （A1、A2）} or {@code (A1-S1)} for plain-text surfaces
     * (RSS descriptions, email alerts, webhook pushes) that have no citation rail.
     */
    public static String stripInlineCitations(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String cleaned = INLINE_CITE_BLOCK.matcher(text).replaceAll("");
        cleaned = BARE_ARTICLE_REF.matcher(cleaned).replaceAll("");
        cleaned = SPACE_BEFORE_CJK_PUNCT.matcher(cleaned).replaceAll("$1");
        cleaned = MULTI_HORIZONTAL_SPACE.matcher(cleaned).replaceAll(" ");
        return cleaned.trim();
    }

    /**
     * Cleans inline citations and whitespace, then truncates {@code text} to at most
     * {@code maxChars} characters, preferring sentence endings and clause/word boundaries
     * inside the {@code [55%, 100%]} window without splitting numbers or ASCII words.
     */
    public static String smartTruncate(String text, int maxChars) {
        if (text == null || text.isBlank() || maxChars <= 0) {
            return "";
        }
        String cleaned = COLLAPSE_WHITESPACE.matcher(stripInlineCitations(text)).replaceAll(" ").trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        if (cleaned.length() <= maxChars) {
            return cleaned;
        }
        if (maxChars == 1) {
            return "…";
        }

        int minLen = Math.max(1, (int) (maxChars * 0.55));
        int upperSentenceIdx = Math.min(cleaned.length() - 1, maxChars - 1);

        // 1. Prefer complete sentence endings inside [minLen, maxChars].
        for (int i = upperSentenceIdx; i >= minLen - 1; i--) {
            char ch = cleaned.charAt(i);
            if (TERMINAL_SENTENCE_PUNCT.indexOf(ch) >= 0) {
                return cleaned.substring(0, i + 1).trim();
            }
            if (SOFT_SENTENCE_PUNCT.indexOf(ch) >= 0) {
                String candidate = TRAILING_CONNECTORS.matcher(cleaned.substring(0, i)).replaceAll("").trim();
                if (!candidate.isEmpty()) {
                    return candidate + "…";
                }
            }
        }

        // 2. Fall back to clause punctuation or whitespace inside [minLen, maxChars - 1].
        int upperClauseIdx = Math.min(cleaned.length() - 1, maxChars - 2);
        for (int i = upperClauseIdx; i >= minLen - 1; i--) {
            char ch = cleaned.charAt(i);
            if (CLAUSE_BOUNDARY_CHARS.indexOf(ch) < 0) {
                continue;
            }
            // Avoid splitting formatted numbers like 1,000.
            if (ch == ',' && i > 0 && i + 1 < cleaned.length()
                    && Character.isDigit(cleaned.charAt(i - 1))
                    && Character.isDigit(cleaned.charAt(i + 1))) {
                continue;
            }
            String candidate = TRAILING_CONNECTORS.matcher(cleaned.substring(0, i)).replaceAll("").trim();
            if (!candidate.isEmpty()) {
                return candidate + "…";
            }
        }

        // 3. Hard cut near maxChars - 1, backing off when feasible to avoid splitting ASCII words/decimals.
        int cut = Math.min(cleaned.length(), maxChars - 1);
        if (cut < cleaned.length() && isWordOrNumberBoundarySplit(cleaned, cut)) {
            int backoff = cut;
            while (backoff > minLen && isAsciiWordOrNumberChar(cleaned, backoff - 1)) {
                backoff--;
            }
            if (backoff >= minLen && backoff < cut) {
                cut = backoff;
            }
        }
        String candidate = TRAILING_CONNECTORS.matcher(cleaned.substring(0, cut)).replaceAll("").trim();
        if (candidate.isEmpty()) {
            candidate = cleaned.substring(0, Math.min(cleaned.length(), maxChars - 1)).trim();
        }
        return candidate + "…";
    }

    private static boolean isWordOrNumberBoundarySplit(String s, int cut) {
        return cut > 0 && cut < s.length()
                && isAsciiWordOrNumberChar(s, cut - 1)
                && isAsciiWordOrNumberChar(s, cut);
    }

    private static boolean isAsciiWordOrNumberChar(String s, int idx) {
        char ch = s.charAt(idx);
        if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) {
            return true;
        }
        if ((ch == '.' || ch == ',' || ch == '_') && idx > 0 && idx + 1 < s.length()) {
            char prev = s.charAt(idx - 1);
            char next = s.charAt(idx + 1);
            return Character.isDigit(prev) && Character.isDigit(next);
        }
        return ch == '%' && idx > 0 && Character.isDigit(s.charAt(idx - 1));
    }
}
