package com.pulsehub.api.common;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared reader-facing editorial copy helpers for Markdown exports, RSS feeds,
 * and email/webhook notifications.
 */
public final class EditorialTextUtils {

    private static final Pattern INLINE_CITE_BLOCK = Pattern.compile(
            "[ \\t]*\\[\\s*A\\d+-S\\d+(?:\\s*[,，、;；\\s]\\s*A\\d+-S\\d+)*\\s*\\]"
    );
    private static final Pattern BARE_ARTICLE_REF = Pattern.compile(
            "[ \\t]*[（(]\\s*A\\d+(?:\\s*[,，、;；\\s]\\s*A\\d+)*\\s*[）)]"
    );
    private static final Pattern SPACE_BEFORE_CJK_PUNCT = Pattern.compile(
            "[ \\t]+([。！？，；：、）》」』])"
    );
    private static final Pattern MULTI_HORIZONTAL_SPACE = Pattern.compile("[ \\t]{2,}");

    private EditorialTextUtils() {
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
     * Strips machine citation tags like {@code [A1-S1]}, {@code [A1-S1, A2-S2]},
     * and stray bare article refs like {@code （A1、A2）} for plain-text surfaces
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
}
