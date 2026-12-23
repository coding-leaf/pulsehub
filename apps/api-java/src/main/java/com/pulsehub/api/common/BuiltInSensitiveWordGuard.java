package com.pulsehub.api.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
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
 *   <li>Tier 1 ({@code hard_block}): Fail-Closed exclusion from feeds, trends, RSS, Q&amp;A, and digests.
 *       Cannot be overridden by dynamic {@code allow_context} rules.</li>
 *   <li>Tier 2 ({@code leader_no_direct_naming}): excluded from hot keywords/trends and replaced with
 *       formal neutral references in display text without double-title artifacts.</li>
 *   <li>Finance advice rules: normalized phrase + ticker advice detection.</li>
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
    private static final String ASCII_CHAR_GAP = "[\\s.\\-_*|/]?";
    private static final String GAP_CHARS =
            "[\\s\\u200b-\\u200f\\u2060\\ufeff\\u00ad·•・‧\\-_./\\\\|*~^`'\"+×=：:，,、；;（）()\\[\\]{}<>《》【】]*";
    private static final String LEADER_GAP = GAP_CHARS;
    private static final String TWO_CHAR_GAP = GAP_CHARS;

    private static final CompiledLexicon LEXICON = loadLexicon();

    private BuiltInSensitiveWordGuard() {
    }

    public static String lexiconVersion() {
        return LEXICON.version();
    }

    public static int builtinTier1Count() {
        return LEXICON.tier1Count();
    }

    public static Map<String, Integer> builtinCategoryCounts() {
        return LEXICON.categoryCounts();
    }

    public static int builtinLeaderCount() {
        return LEXICON.leaders().size();
    }

    public static int builtinFinanceRuleCount() {
        return LEXICON.financePhrases().size() + (LEXICON.tickerAdvicePattern() != null ? 1 : 0);
    }

    public static String normalizeForMatch(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC);
        String stripped = ZERO_WIDTH_RE.matcher(nfkc).replaceAll("");
        String simplified = applyTraditionalToSimplified(stripped);
        return simplified.toLowerCase(Locale.ROOT);
    }

    public static String compactForMatch(String text) {
        String norm = normalizeForMatch(text);
        if (norm.isEmpty()) {
            return "";
        }
        return INLINE_SEP_RE.matcher(norm).replaceAll("");
    }

    public static Optional<SensitiveMatch> findHardBlockMatch(String text) {
        return findHardBlockMatch(text, DynamicRulesSnapshot.EMPTY);
    }

    public static Optional<SensitiveMatch> findHardBlockMatch(String text, DynamicRulesSnapshot dynamicRules) {
        List<SensitiveMatch> matches = findAllHardBlockMatches(text, dynamicRules, true);
        return matches.isEmpty() ? Optional.empty() : Optional.of(matches.get(0));
    }

    public static boolean hasHardBlockSignal(String text) {
        return findHardBlockMatch(text, DynamicRulesSnapshot.EMPTY).isPresent();
    }

    public static boolean hasHardBlockSignal(String text, DynamicRulesSnapshot dynamicRules) {
        return findHardBlockMatch(text, dynamicRules).isPresent();
    }

    public static boolean hasAnyHardBlockSignal(String... texts) {
        return hasAnyHardBlockSignal(DynamicRulesSnapshot.EMPTY, texts);
    }

    public static boolean hasAnyHardBlockSignal(DynamicRulesSnapshot dynamicRules, String... texts) {
        if (texts == null) {
            return false;
        }
        for (String text : texts) {
            if (hasHardBlockSignal(text, dynamicRules)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> findInvestmentAdviceMatches(String text) {
        return findInvestmentAdviceMatches(text, DynamicRulesSnapshot.EMPTY);
    }

    public static List<String> findInvestmentAdviceMatches(String text, DynamicRulesSnapshot dynamicRules) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String norm = normalizeForMatch(text);
        if (norm.isEmpty()) {
            return List.of();
        }
        String compact = INLINE_SEP_RE.matcher(norm).replaceAll("");
        Set<String> hits = new LinkedHashSet<>();

        for (FinancePhrase phrase : LEXICON.financePhrases()) {
            if (phrase.isAscii()) {
                if (phrase.asciiPattern().matcher(norm).find()) {
                    hits.add(phrase.raw());
                }
            } else if (!phrase.compact().isEmpty() && compact.contains(phrase.compact())) {
                hits.add(phrase.raw());
            }
        }

        if (LEXICON.tickerAdvicePattern() != null && LEXICON.tickerAdvicePattern().matcher(norm).find()) {
            Matcher matcher = LEXICON.tickerAdvicePattern().matcher(norm);
            while (matcher.find()) {
                hits.add(matcher.group());
            }
        }

        if (dynamicRules != null && dynamicRules.financeAdvicePhrases() != null) {
            for (FinancePhrase phrase : dynamicRules.financeAdvicePhrases()) {
                if (phrase.isAscii()) {
                    if (phrase.asciiPattern().matcher(norm).find()) {
                        hits.add(phrase.raw());
                    }
                } else if (!phrase.compact().isEmpty() && compact.contains(phrase.compact())) {
                    hits.add(phrase.raw());
                }
            }
        }

        return List.copyOf(hits);
    }

    public static boolean hasInvestmentAdviceSignal(String text) {
        return !findInvestmentAdviceMatches(text, DynamicRulesSnapshot.EMPTY).isEmpty();
    }

    public static boolean hasInvestmentAdviceSignal(String text, DynamicRulesSnapshot dynamicRules) {
        return !findInvestmentAdviceMatches(text, dynamicRules).isEmpty();
    }

    public static boolean containsLeaderName(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String norm = normalizeForMatch(text);
        if (norm.isEmpty()) {
            return false;
        }
        for (LeaderPattern entry : LEXICON.leaderDetectPatterns()) {
            if (entry.pattern().matcher(norm).find()) {
                return true;
            }
        }
        return false;
    }

    public static List<String> findLeaderMentions(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String norm = normalizeForMatch(text);
        if (norm.isEmpty()) {
            return List.of();
        }
        Set<String> mentions = new LinkedHashSet<>();
        for (LeaderPattern entry : LEXICON.leaderDetectPatterns()) {
            if (entry.pattern().matcher(norm).find()) {
                mentions.add(entry.name());
            }
        }
        return List.copyOf(mentions);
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
     * Strict user-input fence combining Tier-1 hard-block (incl. dynamic blacklist),
     * Tier-2 leader full-name detection (incl. traditional/zero-width/punctuation obfuscations),
     * and exact Tier-2 split trend fragments. Blank/whitespace-only inputs return {@code false}.
     */
    public static boolean hasUserInputBlockedSignal(String text) {
        return hasUserInputBlockedSignal(text, DynamicRulesSnapshot.EMPTY);
    }

    public static boolean hasUserInputBlockedSignal(String text, DynamicRulesSnapshot dynamicRules) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String trimmed = text.trim();
        if (hasHardBlockSignal(trimmed, dynamicRules) || containsLeaderName(trimmed)) {
            return true;
        }
        String compact = compactForMatch(trimmed);
        return !compact.isEmpty() && LEXICON.trendBlockedFragments().contains(compact);
    }

    public static boolean hasAnyUserInputBlockedSignal(DynamicRulesSnapshot dynamicRules, String... texts) {
        if (texts == null) {
            return false;
        }
        for (String text : texts) {
            if (hasUserInputBlockedSignal(text, dynamicRules)) {
                return true;
            }
        }
        return false;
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
            result = applyTraditionalToSimplified(Normalizer.normalize(result, Normalizer.Form.NFKC));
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
                result = applyTraditionalToSimplified(Normalizer.normalize(result, Normalizer.Form.NFKC));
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

    public static InspectionResult inspect(String text, DynamicRulesSnapshot dynamicRules) {
        String input = text == null ? "" : text;
        DynamicRulesSnapshot rules = dynamicRules != null ? dynamicRules : DynamicRulesSnapshot.EMPTY;
        List<SensitiveMatch> hardBlockMatches = findAllHardBlockMatches(input, rules, false);
        List<String> financeMatches = findInvestmentAdviceMatches(input, rules);
        List<String> leaderMentions = findLeaderMentions(input);
        String sanitized = sanitizeLeaderNames(input);
        boolean blocked = !hardBlockMatches.isEmpty() || !financeMatches.isEmpty();
        String action;
        if (blocked) {
            action = "block";
        } else if (!leaderMentions.isEmpty()) {
            action = "sanitize";
        } else {
            action = "pass";
        }
        return new InspectionResult(
                blocked,
                action,
                hardBlockMatches,
                financeMatches,
                leaderMentions,
                sanitized
        );
    }

    public static FinancePhrase compileFinancePhrase(String rawTerm) {
        String raw = rawTerm == null ? "" : rawTerm.trim();
        String norm = normalizeForMatch(raw);
        if (norm.isEmpty()) {
            return null;
        }
        boolean ascii = isAsciiAlnumPhrase(norm);
        if (ascii) {
            Pattern pattern = buildFinanceAsciiPattern(norm);
            return new FinancePhrase(raw, norm.replaceAll("\\s+", ""), true, pattern);
        }
        String compact = INLINE_SEP_RE.matcher(norm).replaceAll("");
        return new FinancePhrase(raw, compact, false, null);
    }

    public static DynamicTermPattern compileDynamicBlockTerm(String term, String category) {
        String raw = term == null ? "" : term.trim();
        String norm = normalizeForMatch(raw);
        String compact = INLINE_SEP_RE.matcher(norm).replaceAll("");
        if (compact.isEmpty()) {
            return null;
        }
        String resolvedCategory = (category == null || category.isBlank()) ? "custom" : category.trim();
        if (isAsciiAlnumPhrase(norm)) {
            Pattern pat = Pattern.compile(
                    "(?<![a-z0-9])" + buildAsciiFlexibleBody(norm) + "(?![a-z0-9])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
            );
            return new DynamicTermPattern(resolvedCategory, raw, compact, pat, false);
        }
        if (compact.length() <= 2) {
            return new DynamicTermPattern(
                    resolvedCategory, raw, compact, buildSpacedRegex(compact, TWO_CHAR_GAP, true), false
            );
        }
        if (Character.isDigit(compact.charAt(0))) {
            Pattern pat = Pattern.compile(
                    "(?<!\\d)" + Pattern.quote(compact),
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
            );
            return new DynamicTermPattern(resolvedCategory, raw, compact, pat, true);
        }
        return new DynamicTermPattern(resolvedCategory, raw, compact, null, false);
    }

    private static List<SensitiveMatch> findAllHardBlockMatches(
            String text,
            DynamicRulesSnapshot dynamicRules,
            boolean stopAtFirst
    ) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String norm = normalizeForMatch(text);
        if (norm.isEmpty()) {
            return List.of();
        }

        // Built-in Tier-1 checks against built-in allow_contexts ONLY (dynamic allow_context cannot weaken Tier-1).
        String builtinMaskedNorm = maskAllowContexts(norm, LEXICON.allowContexts());
        String builtinCompact = maskAllowContexts(
                INLINE_SEP_RE.matcher(norm).replaceAll(""),
                LEXICON.allowContexts()
        );

        List<SensitiveMatch> matches = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        for (TermPattern entry : LEXICON.digitPatterns()) {
            if (entry.pattern().matcher(builtinMaskedNorm).find()) {
                addUniqueMatch(matches, seenKeys, new SensitiveMatch("hard_block", entry.category(), entry.term(), "builtin"));
                if (stopAtFirst) {
                    return matches;
                }
            }
        }
        for (TermPattern entry : LEXICON.asciiPatterns()) {
            if (entry.pattern().matcher(builtinMaskedNorm).find()) {
                addUniqueMatch(matches, seenKeys, new SensitiveMatch("hard_block", entry.category(), entry.term(), "builtin"));
                if (stopAtFirst) {
                    return matches;
                }
            }
        }
        for (TermPattern entry : LEXICON.shortPatterns2Char()) {
            if (entry.pattern().matcher(builtinMaskedNorm).find()) {
                addUniqueMatch(matches, seenKeys, new SensitiveMatch("hard_block", entry.category(), entry.term(), "builtin"));
                if (stopAtFirst) {
                    return matches;
                }
            }
        }
        for (ExactTerm entry : LEXICON.exactTerms3Plus()) {
            boolean hit = entry.digitPrefixedPattern() != null
                    ? entry.digitPrefixedPattern().matcher(builtinCompact).find()
                    : builtinCompact.contains(entry.compactTerm());
            if (hit) {
                addUniqueMatch(matches, seenKeys, new SensitiveMatch("hard_block", entry.category(), entry.term(), "builtin"));
                if (stopAtFirst) {
                    return matches;
                }
            }
        }

        // Dynamic block rules may respect both built-in and dynamic allow_contexts.
        if (dynamicRules != null && !dynamicRules.blockRules().isEmpty()) {
            String dynMaskedNorm = dynamicRules.allowContexts().isEmpty()
                    ? builtinMaskedNorm
                    : maskAllowContexts(builtinMaskedNorm, dynamicRules.allowContexts());
            String dynCompact = dynamicRules.allowContexts().isEmpty()
                    ? builtinCompact
                    : maskAllowContexts(builtinCompact, dynamicRules.allowContexts());

            for (DynamicTermPattern entry : dynamicRules.blockRules()) {
                boolean hit;
                if (entry.pattern() != null) {
                    String target = entry.matchCompact() ? dynCompact : dynMaskedNorm;
                    hit = entry.pattern().matcher(target).find();
                } else {
                    hit = dynCompact.contains(entry.compactTerm());
                }
                if (hit) {
                    addUniqueMatch(matches, seenKeys, new SensitiveMatch("hard_block", entry.category(), entry.term(), "dynamic"));
                    if (stopAtFirst) {
                        return matches;
                    }
                }
            }
        }

        return matches;
    }

    private static void addUniqueMatch(List<SensitiveMatch> target, Set<String> seenKeys, SensitiveMatch match) {
        String key = match.source() + ":" + match.category() + ":" + match.term();
        if (seenKeys.add(key)) {
            target.add(match);
        }
    }

    private static String applyTraditionalToSimplified(String input) {
        Map<Character, Character> map = LEXICON != null ? LEXICON.tradToSimp() : Map.of();
        if (map.isEmpty() || input.isEmpty()) {
            return input;
        }
        StringBuilder sb = null;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            Character mapped = map.get(c);
            if (mapped != null) {
                if (sb == null) {
                    sb = new StringBuilder(input.length());
                    sb.append(input, 0, i);
                }
                sb.append(mapped);
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : input;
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

    private static Pattern buildDigitPattern(String normTerm) {
        if (normTerm.contains("/")) {
            // Mirrors Python _build_digit_pattern: keeps slash explicit and prevents dates like 2026/6/4 from matching 6/4.
            StringBuilder body = new StringBuilder();
            for (int i = 0; i < normTerm.length(); i++) {
                char ch = normTerm.charAt(i);
                if (ch == '/') {
                    body.append("[\\s\\u200b-\\u200f]*/[\\s\\u200b-\\u200f]*");
                } else {
                    body.append(Pattern.quote(String.valueOf(ch)));
                }
            }
            if (normTerm.length() <= 4) {
                return Pattern.compile("(?<![\\d./\\-])" + body + "(?![\\d./\\-])");
            }
            return Pattern.compile("(?<!\\d)" + body + "(?!\\d)");
        }
        if (normTerm.contains(".") || normTerm.contains("-")) {
            StringBuilder body = new StringBuilder();
            for (int i = 0; i < normTerm.length(); i++) {
                char ch = normTerm.charAt(i);
                if (ch == '.' || ch == '-') {
                    body.append("[\\s\\u200b-\\u200f]*")
                            .append(Pattern.quote(String.valueOf(ch)))
                            .append("[\\s\\u200b-\\u200f]*");
                } else {
                    body.append(Pattern.quote(String.valueOf(ch)));
                }
            }
            return Pattern.compile("(?<!\\d)" + body + "(?!\\d)");
        }
        StringBuilder body = new StringBuilder("(?<!\\d)");
        for (int i = 0; i < normTerm.length(); i++) {
            if (i > 0) {
                body.append(DIGIT_GAP);
            }
            body.append(Pattern.quote(String.valueOf(normTerm.charAt(i))));
        }
        body.append("(?!\\d)");
        return Pattern.compile(body.toString());
    }

    private static Pattern buildFinanceAsciiPattern(String normPhrase) {
        String[] tokens = normPhrase.trim().split("\\s+");
        StringBuilder body = new StringBuilder();
        for (String tok : tokens) {
            if (tok.isEmpty()) {
                continue;
            }
            if (body.length() > 0) {
                body.append("[\\s\\-_]+");
            }
            body.append(Pattern.quote(tok));
        }
        return Pattern.compile(
                "(?<![a-z0-9])" + body + "(?![a-z0-9])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
        );
    }

    private static String buildAsciiFlexibleBody(String norm) {
        StringBuilder sb = new StringBuilder();
        boolean prevWasSpace = false;
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!prevWasSpace && sb.length() > 0) {
                    sb.append("[\\s.\\-_*|/]+");
                    prevWasSpace = true;
                }
                continue;
            }
            if (sb.length() > 0 && !prevWasSpace) {
                sb.append(ASCII_CHAR_GAP);
            }
            sb.append(Pattern.quote(String.valueOf(c)));
            prevWasSpace = false;
        }
        return sb.toString();
    }

    private static boolean isAsciiAlnumPhrase(String norm) {
        boolean hasAlnum = false;
        for (int i = 0; i < norm.length(); i++) {
            char c = norm.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                hasAlnum = true;
            } else if (c != ' ' && c != '-' && c != '_' && c != '.') {
                return false;
            }
        }
        return hasAlnum;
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

            Map<Character, Character> tradToSimp = new HashMap<>();
            JsonNode tradNode = root.path("traditional_to_simplified");
            if (tradNode.isObject()) {
                Iterator<Map.Entry<String, JsonNode>> tradFields = tradNode.fields();
                while (tradFields.hasNext()) {
                    Map.Entry<String, JsonNode> entry = tradFields.next();
                    String k = entry.getKey();
                    String v = entry.getValue().asText("");
                    if (k.length() == 1 && v.length() == 1) {
                        tradToSimp.put(k.charAt(0), v.charAt(0));
                    }
                }
            }

            Map<String, Integer> categoryCounts = new LinkedHashMap<>();
            int tier1Count = 0;

            List<TermPattern> digitPatterns = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> digitFields = tier1.path("digit_boundary_terms").fields();
            while (digitFields.hasNext()) {
                Map.Entry<String, JsonNode> entry = digitFields.next();
                int count = 0;
                for (JsonNode termNode : entry.getValue()) {
                    String term = termNode.asText("");
                    String norm = normalizeStatic(term, tradToSimp);
                    if (norm.isEmpty()) {
                        continue;
                    }
                    digitPatterns.add(new TermPattern(entry.getKey(), term, buildDigitPattern(norm)));
                    count++;
                }
                categoryCounts.merge(entry.getKey(), count, Integer::sum);
                tier1Count += count;
            }

            List<TermPattern> asciiPatterns = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> asciiFields = tier1.path("ascii_word_terms").fields();
            while (asciiFields.hasNext()) {
                Map.Entry<String, JsonNode> entry = asciiFields.next();
                int count = 0;
                for (JsonNode termNode : entry.getValue()) {
                    String term = termNode.asText("");
                    String norm = normalizeStatic(term, tradToSimp);
                    if (norm.isEmpty()) {
                        continue;
                    }
                    Pattern pat = Pattern.compile(
                            "(?<![a-z0-9])" + buildAsciiFlexibleBody(norm) + "(?![a-z0-9])",
                            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
                    );
                    asciiPatterns.add(new TermPattern(entry.getKey(), term, pat));
                    count++;
                }
                categoryCounts.merge(entry.getKey(), count, Integer::sum);
                tier1Count += count;
            }

            List<ExactTerm> exactTerms3Plus = new ArrayList<>();
            List<TermPattern> shortPatterns2Char = new ArrayList<>();
            Iterator<Map.Entry<String, JsonNode>> catFields = tier1.path("categories").fields();
            while (catFields.hasNext()) {
                Map.Entry<String, JsonNode> entry = catFields.next();
                int count = 0;
                for (JsonNode termNode : entry.getValue()) {
                    String term = termNode.asText("");
                    String compact = INLINE_SEP_RE.matcher(normalizeStatic(term, tradToSimp)).replaceAll("");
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
                    count++;
                }
                categoryCounts.merge(entry.getKey(), count, Integer::sum);
                tier1Count += count;
            }

            Set<String> allowSet = new LinkedHashSet<>();
            for (JsonNode allowNode : tier1.path("allow_contexts")) {
                String norm = normalizeStatic(allowNode.asText(""), tradToSimp);
                if (!norm.isEmpty()) {
                    allowSet.add(norm);
                }
            }
            List<String> allowContexts = allowSet.stream()
                    .sorted(Comparator.comparingInt(String::length).reversed())
                    .toList();

            List<String> leaders = new ArrayList<>();
            List<LeaderPattern> leaderDetectPatterns = new ArrayList<>();
            List<RawReplacePair> rawReplacePairs = new ArrayList<>();
            for (JsonNode leaderNode : tier2.path("leaders")) {
                String name = leaderNode.path("name").asText("").trim();
                if (name.isEmpty()) {
                    continue;
                }
                leaders.add(name);
                String normName = normalizeStatic(name, tradToSimp);
                String defaultRep = textOrDefault(leaderNode, "default_replacement", "国家领导人");
                leaderDetectPatterns.add(new LeaderPattern(name, buildSpacedRegex(normName, LEADER_GAP, true)));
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
                String normPat = normalizeStatic(pair.pattern(), tradToSimp);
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
                String norm = normalizeStatic(fragNode.asText(""), tradToSimp);
                if (!norm.isEmpty()) {
                    trendBlockedFragments.add(norm);
                }
            }

            List<FinancePhrase> financePhrases = new ArrayList<>();
            Pattern tickerAdvicePattern = null;
            JsonNode financeNode = root.path("finance_advice_rules");
            if (financeNode.isObject()) {
                for (JsonNode phraseNode : financeNode.path("phrases")) {
                    String raw = phraseNode.asText("").trim();
                    String norm = normalizeStatic(raw, tradToSimp);
                    if (norm.isEmpty()) {
                        continue;
                    }
                    if (isAsciiAlnumPhrase(norm)) {
                        Pattern pat = buildFinanceAsciiPattern(norm);
                        financePhrases.add(new FinancePhrase(raw, norm.replaceAll("\\s+", ""), true, pat));
                    } else {
                        String compact = INLINE_SEP_RE.matcher(norm).replaceAll("");
                        if (!compact.isEmpty()) {
                            financePhrases.add(new FinancePhrase(raw, compact, false, null));
                        }
                    }
                }
                String tickerPat = financeNode.path("ticker_advice_pattern").asText("").trim();
                if (!tickerPat.isEmpty()) {
                    tickerAdvicePattern = Pattern.compile(tickerPat, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                }
            }

            return new CompiledLexicon(
                    version,
                    Map.copyOf(tradToSimp),
                    tier1Count,
                    Map.copyOf(categoryCounts),
                    List.copyOf(digitPatterns),
                    List.copyOf(asciiPatterns),
                    List.copyOf(exactTerms3Plus),
                    List.copyOf(shortPatterns2Char),
                    allowContexts,
                    List.copyOf(leaders),
                    List.copyOf(leaderDetectPatterns),
                    List.copyOf(leaderReplaceRules),
                    redundantSuffixPattern,
                    Set.copyOf(trendBlockedFragments),
                    List.copyOf(financePhrases),
                    tickerAdvicePattern
            );
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load built-in sensitive lexicon: " + LEXICON_RESOURCE, ex);
        }
    }

    private static String normalizeStatic(String text, Map<Character, Character> tradToSimp) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC);
        String stripped = ZERO_WIDTH_RE.matcher(nfkc).replaceAll("");
        if (!tradToSimp.isEmpty()) {
            StringBuilder sb = null;
            for (int i = 0; i < stripped.length(); i++) {
                char c = stripped.charAt(i);
                Character mapped = tradToSimp.get(c);
                if (mapped != null) {
                    if (sb == null) {
                        sb = new StringBuilder(stripped.length());
                        sb.append(stripped, 0, i);
                    }
                    sb.append(mapped);
                } else if (sb != null) {
                    sb.append(c);
                }
            }
            if (sb != null) {
                stripped = sb.toString();
            }
        }
        return stripped.toLowerCase(Locale.ROOT);
    }

    private static String textOrDefault(JsonNode node, String field, String fallback) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return fallback;
        }
        String text = value.asText("").trim();
        return text.isEmpty() ? fallback : text;
    }

    public record SensitiveMatch(String tier, String category, String term, String source) {

        public SensitiveMatch(String tier, String category, String term) {
            this(tier, category, term, "builtin");
        }
    }

    public record InspectionResult(
            boolean blocked,
            String action,
            List<SensitiveMatch> hardBlockMatches,
            List<String> financeAdviceMatches,
            List<String> leaderMentions,
            String sanitizedText
    ) {
    }

    public record DynamicTermPattern(
            String category,
            String term,
            String compactTerm,
            Pattern pattern,
            boolean matchCompact
    ) {
    }

    public record FinancePhrase(
            String raw,
            String compact,
            boolean isAscii,
            Pattern asciiPattern
    ) {
    }

    public record DynamicRulesSnapshot(
            List<DynamicTermPattern> blockRules,
            List<String> allowContexts,
            List<FinancePhrase> financeAdvicePhrases
    ) {
        public static final DynamicRulesSnapshot EMPTY =
                new DynamicRulesSnapshot(List.of(), List.of(), List.of());
    }

    private record TermPattern(String category, String term, Pattern pattern) {
    }

    private record ExactTerm(String category, String term, String compactTerm, Pattern digitPrefixedPattern) {
    }

    private record LeaderPattern(String name, Pattern pattern) {
    }

    private record RawReplacePair(String pattern, String replacement) {
    }

    private record ReplaceRule(Pattern pattern, String quotedReplacement) {
    }

    private record CompiledLexicon(
            String version,
            Map<Character, Character> tradToSimp,
            int tier1Count,
            Map<String, Integer> categoryCounts,
            List<TermPattern> digitPatterns,
            List<TermPattern> asciiPatterns,
            List<ExactTerm> exactTerms3Plus,
            List<TermPattern> shortPatterns2Char,
            List<String> allowContexts,
            List<String> leaders,
            List<LeaderPattern> leaderDetectPatterns,
            List<ReplaceRule> leaderReplaceRules,
            Pattern redundantSuffixPattern,
            Set<String> trendBlockedFragments,
            List<FinancePhrase> financePhrases,
            Pattern tickerAdvicePattern
    ) {
    }
}
