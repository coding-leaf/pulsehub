package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.RadarPreviewResponse.IgnoredTerm;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure radar term filter and lexical scorer aligned with
 * {@code apps/worker-py/src/pulsehub_worker/pipeline/radar_matcher.py}.
 */
public final class RadarTermAnalyzer {

    private static final Pattern ASCII_TERM_RE = Pattern.compile("^[A-Za-z0-9.+-]+$");
    private static final Pattern HAS_WORD_CHAR_RE = Pattern.compile("[A-Za-z0-9\\u4e00-\\u9fff]");
    private static final Pattern PURE_NUMERIC_DATE_RE = Pattern.compile(
            "^[+-]?\\d+(?:[.,/:-]\\d+)*(?:[%％+年月日季周天时分秒个元亿万倍]+\\d*)*[%％+年月日季周天时分秒个元亿万倍]?$"
    );
    private static final Pattern DATE_FRAGMENT_RE = Pattern.compile("^[年月日][\\u4e00-\\u9fff]{1,3}$");

    public static final Set<String> STANDALONE_STOPWORDS = Set.of(
            "美国", "中国", "日本", "韩国", "欧洲", "英国", "德国", "法国",
            "全球", "国际", "国内", "我国",
            "市场", "公司", "企业", "行业", "政府", "部门",
            "平台", "产品", "系统", "服务", "技术", "项目",
            "发展", "增长", "下降", "上涨", "下跌",
            "同比", "环比", "新高", "新低",
            "最新", "近期", "今年", "去年", "明年", "目前",
            "消息", "报道", "数据", "报告",
            "数据发布时点", "发布", "发布时间", "统计周期",
            "时间", "日期", "来源", "主体", "合作主体", "施压主体"
    );

    private RadarTermAnalyzer() {
    }

    public static AnalysisResult analyze(List<String> entities, List<String> keywords) {
        Set<String> seenLower = new LinkedHashSet<>();
        List<String> effectiveEntities = new ArrayList<>();
        List<String> effectiveKeywords = new ArrayList<>();
        List<IgnoredTerm> ignored = new ArrayList<>();

        filterInto(entities, seenLower, effectiveEntities, ignored);
        filterInto(keywords, seenLower, effectiveKeywords, ignored);

        List<String> effectiveTerms = new ArrayList<>(effectiveEntities.size() + effectiveKeywords.size());
        effectiveTerms.addAll(effectiveEntities);
        effectiveTerms.addAll(effectiveKeywords);

        return new AnalysisResult(
                List.copyOf(effectiveEntities),
                List.copyOf(effectiveKeywords),
                List.copyOf(effectiveTerms),
                List.copyOf(ignored)
        );
    }

    private static void filterInto(
            List<String> rawTerms,
            Set<String> seenLower,
            List<String> target,
            List<IgnoredTerm> ignored
    ) {
        if (rawTerms == null || rawTerms.isEmpty()) {
            return;
        }
        for (String raw : rawTerms) {
            if (raw == null) {
                continue;
            }
            String term = raw.trim();
            if (term.isEmpty()) {
                continue;
            }
            if (term.length() < 2) {
                ignored.add(new IgnoredTerm(term, "too_short", "词条过短（需至少 2 个字符），已忽略"));
                continue;
            }
            if (!HAS_WORD_CHAR_RE.matcher(term).find()) {
                ignored.add(new IgnoredTerm(term, "invalid_chars", "缺少有效中英文字符，已忽略"));
                continue;
            }
            if (PURE_NUMERIC_DATE_RE.matcher(term).matches() || DATE_FRAGMENT_RE.matcher(term).matches()) {
                ignored.add(new IgnoredTerm(term, "numeric_or_date", "纯数字或日期片段噪音过高，已忽略"));
                continue;
            }
            String lowered = term.toLowerCase(Locale.ROOT);
            if (STANDALONE_STOPWORDS.contains(lowered)) {
                ignored.add(new IgnoredTerm(term, "stopword", "通用泛词命中范围过宽，已忽略"));
                continue;
            }
            if (seenLower.add(lowered)) {
                target.add(term);
            }
        }
    }

    public static boolean containsTerm(String haystack, String term) {
        if (haystack == null || haystack.isEmpty() || term == null || term.isEmpty()) {
            return false;
        }
        if (ASCII_TERM_RE.matcher(term).matches()) {
            Pattern boundary = Pattern.compile(
                    "(?<![A-Za-z0-9])" + Pattern.quote(term) + "(?![A-Za-z0-9])",
                    Pattern.CASE_INSENSITIVE
            );
            return boundary.matcher(haystack).find();
        }
        return haystack.toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT));
    }

    /**
     * Aligned degraded lexical-only scoring formula shared with Python {@code radar_matcher.py}.
     * <ul>
     *   <li>0 hits -> {@code 0.0}</li>
     *   <li>1 entity hit -> {@code 0.72}</li>
     *   <li>1 keyword hit -> {@code 0.64}</li>
     *   <li>2+ hits -> {@code min(0.95, 0.72 + 0.10 * (hitCount - 1) + (entityHit ? 0.06 : 0.0))}</li>
     * </ul>
     */
    public static double computeDegradedScore(int entityHits, int keywordHits) {
        int totalHits = entityHits + keywordHits;
        if (totalHits <= 0) {
            return 0.0;
        }
        if (totalHits == 1) {
            return entityHits > 0 ? 0.72 : 0.64;
        }
        double score = 0.72 + 0.10 * (totalHits - 1) + (entityHits > 0 ? 0.06 : 0.0);
        return Math.min(0.95, Math.round(score * 1000.0) / 1000.0);
    }

    public static String formatMatchReason(List<String> matchedEntities, List<String> matchedKeywords) {
        int eCount = matchedEntities.size();
        int kCount = matchedKeywords.size();
        if (eCount > 0 && kCount > 0) {
            return "命中关注对象（" + String.join("、", matchedEntities) + "）与关键词（"
                    + String.join("、", matchedKeywords) + "）";
        }
        if (eCount > 0) {
            return "命中关注对象：" + String.join("、", matchedEntities);
        }
        return "命中关键词：" + String.join("、", matchedKeywords);
    }

    public record AnalysisResult(
            List<String> effectiveEntities,
            List<String> effectiveKeywords,
            List<String> effectiveTerms,
            List<IgnoredTerm> ignoredTerms
    ) {
    }
}
