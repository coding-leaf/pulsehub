package com.pulsehub.api.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mandatory built-in tiered sensitive-word guard and state-leader name sanitizer.
 * Mirrors {@code apps/worker-py/src/pulsehub_worker/ai/sensitive_guard.py} using the identical
 * {@code /compliance/sensitive_lexicon.json} resource (cannot be disabled via env config).
 *
 * <ul>
 *   <li>Tier 1 ({@code hard_block}): Fail-Closed exclusion from feeds, trends, RSS, Q&amp;A, and digests.</li>
 *   <li>Tier 2 ({@code leader_no_direct_naming}): excluded from hot keywords/trends and replaced with
 *       formal neutral references in display text without double-title artifacts.</li>
 * </ul>
 */
public final class BuiltInSensitiveWordGuard {

    private static final String LEXICON_RESOURCE = "/compliance/sensitive_lexicon.json";

    private static final Pattern ZERO_WIDTH_RE = Pattern.compile(
            "[\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u206f\\ufeff\\u00ad\\u180e\\u034f]"
    );
    private static final Pattern INLINE_SEP_RE = Pattern.compile(
            "[\\s\\u200b-\\u200f\\u2060\\ufeff\\u00ad·•・‧\\-_./\\\\|*~^`'\"+×=：:，,、；;（）()\\[\\]{}<>《》【】]+"
    );
    private static final String DIGIT_GAP = "[\\s\\u200b-\\u200f\\u2060\\ufeff\\u00ad·•・‧\\-_./]*";
    private static final String LEADER_GAP = "[\\s\\u200b-\\u200f\\u2060\\ufeff\\u00ad·•・‧\\-_.]*";
    private static final String TWO_CHAR_GAP = "[\\s\\u200b-\\u200f\\u2060\\ufeff\\u00ad·•・‧\\-_/*~^`'\"+]*";

    private static final CompiledLexicon LEXICON = loadLexicon();

    private BuiltInSensitiveWordGuard() {
    }

    public static String lexiconVersion() {
        return LEXICON.version();
    }

    public static String normalizeForMatch(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC);
        return ZERO_WIDTH_RE.matcher(nfkc).replaceAll("").toLowerCase(Locale.ROOT);
    }

    public static String compactForMatch(String text) {
        String norm = normalizeForMatch(text);
        if (norm.isEmpty()) {
            return "";
        }
        return INLINE_SEP_RE.matcher(norm).replaceAll("");
    }

    public static Optional<SensitiveMatch> findHardBlockMatch(String text) {
        if (text == null || text.isEmpty()) {
            return Optional.empty();
        }
        String norm = normalizeForMatch(text);
        if (norm.isEmpty()) {
            return Optional.empty();
        }

        String maskedNorm = maskAllowContexts(norm, LEXICON.allowContexts());
        String compact = maskAllowContexts(INLINE_SEP_RE.matcher(norm).replaceAll(""), LEXICON.allowContexts());

        for (TermPattern entry : LEXICON.digitPatterns()) {
            if (entry.pattern().matcher(maskedNorm).find()) {
                return Optional.of(new SensitiveMatch("hard_block", entry.category(), entry.term()));
            }
        }
        for (TermPattern entry : LEXICON.asciiPatterns()) {
            if (entry.pattern().matcher(maskedNorm).find()) {
                return Optional.of(new SensitiveMatch("hard_block", entry.category(), entry.term()));
            }
        }
        for (TermPattern entry : LEXICON.shortPatterns2Char()) {
            if (entry.pattern().matcher(maskedNorm).find()) {
                return Optional.of(new SensitiveMatch("hard_block", entry.category(), entry.term()));
            }
        }
        for (ExactTerm entry : LEXICON.exactTerms3Plus()) {
            if (entry.digitPrefixedPattern() != null) {
                if (entry.digitPrefixedPattern().matcher(compact).find()) {
                    return Optional.of(new SensitiveMatch("hard_block", entry.category(), entry.term()));
                }
            } else if (compact.contains(entry.compactTerm())) {
                return Optional.of(new SensitiveMatch("hard_block", entry.category(), entry.term()));
            }
        }
        return Optional.empty();
    }

    public static boolean hasHardBlockSignal(String text) {
        return findHardBlockMatch(text).isPresent();
    }

    public static boolean hasAnyHardBlockSignal(String... texts) {
        if (texts == null) {
            return false;
        }
        for (String text : texts) {
            if (hasHardBlockSignal(text)) {
                return true;
            }
        }
        return false;
    }

    public static boolean containsLeaderName(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String norm = normalizeForMatch(text);
        if (norm.isEmpty()) {
            return false;
        }
        for (Pattern pat : LEXICON.leaderDetectPatterns()) {
            if (pat.matcher(norm).find()) {
                return true;
            }
        }
        return false;
    }

    public static boolean isSensitiveTrendKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return true;
        }
        String raw = keyword.trim();
        if (hasHardBlockSignal(raw) || containsLeaderName(raw)) {
            return true;
        }
        String compact = compactForMatch(raw);
        return LEXICON.trendBlockedFragments().contains(compact);
    }

    /**
     * Replaces Tier-2 leader names (and surrounding titles) with whitespace prior to trend n-gram extraction,
     * preventing partial fragments (e.g. {@code 习近}, {@code 近平}) from entering hot keyword lists.
     */
    public static String stripLeaderNames(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        String result = ZERO_WIDTH_RE.matcher(text).replaceAll("");
        if (!containsLeaderName(result)) {
            return result;
        }
        for (ReplaceRule rule : LEXICON.leaderReplaceRules()) {
            result = rule.pattern().matcher(result).replaceAll(" ");
        }
        if (containsLeaderName(result)) {
            result = Normalizer.normalize(result, Normalizer.Form.NFKC);
            for (ReplaceRule rule : LEXICON.leaderReplaceRules()) {
                result = rule.pattern().matcher(result).replaceAll(" ");
            }
        }
        return result;
    }

    /**
     * Deterministically replaces direct Tier-2 leader names with formal neutral references
     * (e.g., {@code 习近平总书记} -&gt; {@code 中方领导人}, {@code 习近平主席} -&gt; {@code 国家领导人})
     * and strips any redundant adjacent title fragments.
     */
    public static String sanitizeLeaderNames(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = text;
        if (containsLeaderName(result)) {
            result = ZERO_WIDTH_RE.matcher(result).replaceAll("");
            for (ReplaceRule rule : LEXICON.leaderReplaceRules()) {
                result = rule.pattern().matcher(result).replaceAll(rule.quotedReplacement());
            }
            if (containsLeaderName(result)) {
                result = Normalizer.normalize(result, Normalizer.Form.NFKC);
                for (ReplaceRule rule : LEXICON.leaderReplaceRules()) {
                    result = rule.pattern().matcher(result).replaceAll(rule.quotedReplacement());
                }
            }
        }
        if (LEXICON.redundantSuffixPattern() != null && result.contains("领导人")) {
            result = LEXICON.redundantSuffixPattern().matcher(result).replaceAll("$1");
        }
        return result;
    }

    private static String maskAllowContexts(String text, List<String> allowContexts) {
        String masked = text;
        for (String phrase : allowContexts) {
            if (masked.contains(phrase)) {
                if (phrase.startsWith("维尼熊")) {
                    // Prevent "小熊维尼熊乐园" from bypassing Tier-1 "小熊维尼".
                    masked = masked.replaceAll("(?<!小熊)" + Pattern.quote(phrase), "\u0000");
                } else {
                    masked = masked.replace(phrase, "\u0000");
                }
            }
        }
        return masked;
    }

    private static Pattern buildSpacedRegex(String term, String gapPattern, boolean caseInsensitive) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < term.length(); i++) {
            if (i > 0) {
                sb.append(gapPattern);
            }
            sb.append(Pattern.quote(String.valueOf(term.charAt(i))));
        }
        int flags = caseInsensitive ? (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE) : 0;
        return Pattern.compile(sb.toString(), flags);
    }

    private static CompiledLexicon loadLexicon() {
        try (InputStream in = BuiltInSensitiveWordGuard.class.getResourceAsStream(LEXICON_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing built-in sensitive lexicon resource: " + LEXICON_RESOURCE);
            }
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(in);
            String version = textOrDefault(root, "version", "1.0.0");
            JsonNode tier1 = root.path("tier1_hard_block");
            JsonNode tier2 = root.path("tier2_leader_names");

            List<TermPattern> digitPatterns = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> digitFields = tier1.path("digit_boundary_terms").fields();
            while (digitFields.hasNext()) {
                Map.Entry<String, JsonNode> entry = digitFields.next();
                for (JsonNode termNode : entry.getValue()) {
                    String term = termNode.asText("");
                    String norm = normalizeForMatch(term);
                    if (norm.isEmpty()) {
                        continue;
                    }
                    StringBuilder body = new StringBuilder("(?<!\\d)");
                    for (int i = 0; i < norm.length(); i++) {
                        if (i > 0) {
                            body.append(DIGIT_GAP);
                        }
                        body.append(Pattern.quote(String.valueOf(norm.charAt(i))));
                    }
                    body.append("(?!\\d)");
                    digitPatterns.add(new TermPattern(entry.getKey(), term, Pattern.compile(body.toString())));
                }
            }

            List<TermPattern> asciiPatterns = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> asciiFields = tier1.path("ascii_word_terms").fields();
            while (asciiFields.hasNext()) {
                Map.Entry<String, JsonNode> entry = asciiFields.next();
                for (JsonNode termNode : entry.getValue()) {
                    String term = termNode.asText("");
                    String norm = normalizeForMatch(term);
                    if (norm.isEmpty()) {
                        continue;
                    }
                    Pattern pat = Pattern.compile(
                            "(?<![a-z0-9])" + Pattern.quote(norm) + "(?![a-z0-9])",
                            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
                    );
                    asciiPatterns.add(new TermPattern(entry.getKey(), term, pat));
                }
            }

            List<ExactTerm> exactTerms3Plus = new ArrayList<>();
            List<TermPattern> shortPatterns2Char = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> catFields = tier1.path("categories").fields();
            while (catFields.hasNext()) {
                Map.Entry<String, JsonNode> entry = catFields.next();
                for (JsonNode termNode : entry.getValue()) {
                    String term = termNode.asText("");
                    String compact = compactForMatch(term);
                    if (compact.isEmpty()) {
                        continue;
                    }
                    if (compact.length() <= 2) {
                        shortPatterns2Char.add(new TermPattern(
                                entry.getKey(), term, buildSpacedRegex(compact, TWO_CHAR_GAP, true)
                        ));
                    } else if (Character.isDigit(compact.charAt(0))) {
                        // Guard digit-prefixed terms (e.g. "64事件", "89事件") against matches like "1964事件".
                        Pattern digitPrefixed = Pattern.compile(
                                "(?<!\\d)" + Pattern.quote(compact),
                                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
                        );
                        exactTerms3Plus.add(new ExactTerm(entry.getKey(), term, compact, digitPrefixed));
                    } else {
                        exactTerms3Plus.add(new ExactTerm(entry.getKey(), term, compact, null));
                    }
                }
            }

            Set<String> allowSet = new LinkedHashSet<>();
            for (JsonNode allowNode : tier1.path("allow_contexts")) {
                String norm = normalizeForMatch(allowNode.asText(""));
                if (!norm.isEmpty()) {
                    allowSet.add(norm);
                }
            }
            List<String> allowContexts = allowSet.stream()
                    .sorted(Comparator.comparingInt(String::length).reversed())
                    .toList();

            List<Pattern> leaderDetectPatterns = new ArrayList<>();
            List<RawReplacePair> rawReplacePairs = new ArrayList<>();
            for (JsonNode leaderNode : tier2.path("leaders")) {
                String name = leaderNode.path("name").asText("").trim();
                if (name.isEmpty()) {
                    continue;
                }
                String defaultRep = textOrDefault(leaderNode, "default_replacement", "国家领导人");
                leaderDetectPatterns.add(buildSpacedRegex(name, LEADER_GAP, true));
                for (JsonNode trNode : leaderNode.path("title_replacements")) {
                    String patStr = trNode.path("pattern").asText("").trim();
                    String repStr = textOrDefault(trNode, "replacement", defaultRep);
                    if (!patStr.isEmpty()) {
                        rawReplacePairs.add(new RawReplacePair(patStr, repStr));
                    }
                }
                rawReplacePairs.add(new RawReplacePair(name, defaultRep));
            }
            rawReplacePairs.sort(Comparator.comparingInt((RawReplacePair p) -> p.pattern().length()).reversed());

            List<ReplaceRule> leaderReplaceRules = new ArrayList<>(rawReplacePairs.size());
            for (RawReplacePair pair : rawReplacePairs) {
                String normPat = normalizeForMatch(pair.pattern());
                leaderReplaceRules.add(new ReplaceRule(
                        buildSpacedRegex(normPat, LEADER_GAP, true),
                        Matcher.quoteReplacement(pair.replacement())
                ));
            }

            Set<String> suffixSet = new LinkedHashSet<>();
            for (JsonNode suffixNode : tier2.path("redundant_title_suffixes")) {
                String s = suffixNode.asText("").trim();
                if (!s.isEmpty()) {
                    suffixSet.add(s);
                }
            }
            List<String> sortedSuffixes = suffixSet.stream()
                    .sorted(Comparator.comparingInt(String::length).reversed())
                    .toList();
            Pattern redundantSuffixPattern = null;
            if (!sortedSuffixes.isEmpty()) {
                StringBuilder regex = new StringBuilder("(国家领导人|中方领导人|国务院领导人|中央领导人|有关领导人)(?:");
                for (int i = 0; i < sortedSuffixes.size(); i++) {
                    if (i > 0) {
                        regex.append('|');
                    }
                    regex.append(Pattern.quote(sortedSuffixes.get(i)));
                }
                regex.append(")+");
                redundantSuffixPattern = Pattern.compile(regex.toString());
            }

            Set<String> trendBlockedFragments = new HashSet<>();
            for (JsonNode fragNode : tier2.path("trend_blocked_fragments")) {
                String norm = normalizeForMatch(fragNode.asText(""));
                if (!norm.isEmpty()) {
                    trendBlockedFragments.add(norm);
                }
            }

            return new CompiledLexicon(
                    version,
                    List.copyOf(digitPatterns),
                    List.copyOf(asciiPatterns),
                    List.copyOf(exactTerms3Plus),
                    List.copyOf(shortPatterns2Char),
                    allowContexts,
                    List.copyOf(leaderDetectPatterns),
                    List.copyOf(leaderReplaceRules),
                    redundantSuffixPattern,
                    Set.copyOf(trendBlockedFragments)
            );
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load built-in sensitive lexicon: " + LEXICON_RESOURCE, ex);
        }
    }

    private static String textOrDefault(JsonNode node, String field, String fallback) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return fallback;
        }
        String text = value.asText("").trim();
        return text.isEmpty() ? fallback : text;
    }

    public record SensitiveMatch(String tier, String category, String term) {
    }

    private record TermPattern(String category, String term, Pattern pattern) {
    }

    private record ExactTerm(String category, String term, String compactTerm, Pattern digitPrefixedPattern) {
    }

    private record RawReplacePair(String pattern, String replacement) {
    }

    private record ReplaceRule(Pattern pattern, String quotedReplacement) {
    }

    private record CompiledLexicon(
            String version,
            List<TermPattern> digitPatterns,
            List<TermPattern> asciiPatterns,
            List<ExactTerm> exactTerms3Plus,
            List<TermPattern> shortPatterns2Char,
            List<String> allowContexts,
            List<Pattern> leaderDetectPatterns,
            List<ReplaceRule> leaderReplaceRules,
            Pattern redundantSuffixPattern,
            Set<String> trendBlockedFragments
    ) {
    }
}
