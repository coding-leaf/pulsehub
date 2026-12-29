package com.pulsehub.api.service;

import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.domain.EventDocument;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure, deterministic, zero-LLM scorer and Union-Find clustering helper shared by
 * {@link RelatedEventService} and {@link EventCohesionService}.
 *
 * <p>Strictly forbids pure {@code sameChannel} bypasses: low-cosine or zero-keyword-overlap
 * events in the same channel are never treated as related.
 */
public final class EventCohesionScorer {

    static final double VECTOR_RELATED_THRESHOLD = 0.45;
    static final double VECTOR_WITH_OVERLAP_THRESHOLD = 0.30;
    static final double VECTOR_HIGH_SIMILARITY_THRESHOLD = 0.70;
    static final double SAME_CHANNEL_VECTOR_BOOST = 0.04;
    static final int MIN_KEYWORD_OVERLAP = 2;
    static final int MAX_SHARED_KEYWORDS = 5;
    static final int MAX_SUGGESTED_TAGS = 5;
    static final int MAX_FALLBACK_LABEL_LEN = 16;

    private EventCohesionScorer() {
    }

    public record CandidateInput(
            String id,
            String channelKey,
            String title,
            String summaryLead,
            List<Double> centroidVector,
            EventDocument event
    ) {
    }

    public record CandidateFeatures(
            String id,
            String channelKey,
            String title,
            String summaryLead,
            List<Double> centroidVector,
            Set<String> tokens,
            Map<String, String> displayTokens
    ) {
    }

    public record PairScore(
            boolean related,
            double similarity,
            List<String> sharedKeywords,
            String reason
    ) {
    }

    public record TopicCluster(
            String groupId,
            String suggestedLabel,
            List<String> sharedKeywords,
            List<String> memberIds,
            double avgSimilarity
    ) {
    }

    public record ClusterResult(
            List<TopicCluster> groups,
            List<String> outlierIds,
            double avgAllPairSimilarity,
            int totalPairs,
            boolean allConnected
    ) {
    }

    public static CandidateFeatures featuresOf(CandidateInput input) {
        if (input == null) {
            return new CandidateFeatures("", "", "", null, List.of(), Set.of(), Map.of());
        }
        EventDocument sourceEvent = resolveEventForExtraction(input.title(), input.summaryLead(), input.event());
        Map<String, String> displayMap = new LinkedHashMap<>();
        for (String kw : RadarKeywordExtractor.deriveKeywords(sourceEvent)) {
            String cleaned = cleanKeywordToken(kw);
            if (cleaned != null) {
                displayMap.putIfAbsent(cleaned.toLowerCase(Locale.ROOT), cleaned);
            }
        }
        List<Double> vec = input.centroidVector() != null ? List.copyOf(input.centroidVector()) : List.of();
        return new CandidateFeatures(
                input.id(),
                input.channelKey(),
                input.title() != null ? input.title() : "",
                input.summaryLead(),
                vec,
                Set.copyOf(displayMap.keySet()),
                Map.copyOf(displayMap)
        );
    }

    public static List<String> deriveSuggestedTags(EventDocument event, int maxTags) {
        if (event == null || maxTags <= 0) {
            return List.of();
        }
        int cap = Math.min(maxTags, MAX_SUGGESTED_TAGS);
        List<String> tags = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String kw : RadarKeywordExtractor.deriveKeywords(event)) {
            if (tags.size() >= cap) {
                break;
            }
            String cleaned = cleanKeywordToken(kw);
            if (cleaned != null && seen.add(cleaned.toLowerCase(Locale.ROOT))) {
                tags.add(cleaned);
            }
        }
        return List.copyOf(tags);
    }

    private static String cleanKeywordToken(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        // Filter Tier-1/Tier-2/trend-blocked raw tokens BEFORE sanitization so leader names
        // are dropped outright instead of becoming generic "国家领导人" tags or group labels.
        if (trimmed.length() < 2 || BuiltInSensitiveWordGuard.isSensitiveTrendKeyword(trimmed)) {
            return null;
        }
        String sanitized = BuiltInSensitiveWordGuard.sanitizeLeaderNames(trimmed);
        return sanitized.length() >= 2 ? sanitized : null;
    }

    public static Double cosineSimilarity(List<Double> a, List<Double> b) {
        if (a == null || b == null || a.isEmpty() || a.size() != b.size()) {
            return null;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.size(); i++) {
            Double xa = a.get(i);
            Double yb = b.get(i);
            if (xa == null || yb == null) {
                return null;
            }
            double x = xa;
            double y = yb;
            dot += x * y;
            normA += x * x;
            normB += y * y;
        }
        if (normA <= 1e-12 || normB <= 1e-12) {
            return null;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    public static PairScore scorePair(CandidateFeatures a, CandidateFeatures b) {
        if (a == null || b == null) {
            return new PairScore(false, 0.0, List.of(), null);
        }
        Double cosine = cosineSimilarity(a.centroidVector(), b.centroidVector());
        boolean sameChannel = a.channelKey() != null
                && !a.channelKey().isBlank()
                && a.channelKey().equals(b.channelKey());
        List<String> sharedKeywords = findSharedKeywords(a, b);
        int overlap = sharedKeywords.size();
        double lexicalRatio = (a.tokens().isEmpty() || b.tokens().isEmpty())
                ? 0.0
                : (double) overlap / Math.max(1, Math.min(a.tokens().size(), b.tokens().size()));
        String topKeywords = formatTopKeywords(sharedKeywords, 3);

        if (cosine != null) {
            if (cosine <= 0.0) {
                return new PairScore(false, 0.0, List.of(), null);
            }
            double effective = Math.min(1.0, cosine + (sameChannel ? SAME_CHANNEL_VECTOR_BOOST : 0.0));
            boolean related = effective >= VECTOR_RELATED_THRESHOLD
                    || (overlap >= MIN_KEYWORD_OVERLAP && effective >= VECTOR_WITH_OVERLAP_THRESHOLD);
            String reason = null;
            if (related) {
                if (effective >= VECTOR_HIGH_SIMILARITY_THRESHOLD) {
                    reason = "高度相似事件脉络";
                } else if (overlap >= MIN_KEYWORD_OVERLAP) {
                    reason = "共同涉及：" + topKeywords;
                } else {
                    reason = "同主题相关进展";
                }
            }
            return new PairScore(related, round3(effective), sharedKeywords, reason);
        }

        // No-vector fallback: strictly forbid pure sameChannel bypass.
        if (overlap == 0) {
            return new PairScore(false, 0.0, List.of(), null);
        }
        boolean related = overlap >= MIN_KEYWORD_OVERLAP;
        double similarity = Math.min(
                0.92,
                0.24 + (sameChannel ? 0.06 : 0.0) + lexicalRatio * 0.50 + Math.min(0.15, overlap * 0.05)
        );
        String reason = related ? "共同涉及：" + topKeywords : null;
        return new PairScore(related, round3(similarity), sharedKeywords, reason);
    }

    public static ClusterResult cluster(List<CandidateFeatures> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return new ClusterResult(List.of(), List.of(), 0.0, 0, false);
        }
        int n = candidates.size();
        if (n == 1) {
            return new ClusterResult(List.of(), List.of(candidates.get(0).id()), 1.0, 0, true);
        }

        UnionFind uf = new UnionFind(n);
        double[][] pairSims = new double[n][n];
        double totalSimSum = 0.0;
        int totalPairs = 0;

        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                PairScore score = scorePair(candidates.get(i), candidates.get(j));
                pairSims[i][j] = score.similarity();
                pairSims[j][i] = score.similarity();
                totalSimSum += score.similarity();
                totalPairs++;
                if (score.related()) {
                    uf.union(i, j);
                }
            }
        }

        Map<Integer, List<Integer>> components = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            components.computeIfAbsent(uf.find(i), ignored -> new ArrayList<>()).add(i);
        }

        List<TopicCluster> rawGroups = new ArrayList<>();
        List<String> outliers = new ArrayList<>();

        for (List<Integer> memberIndices : components.values()) {
            if (memberIndices.size() < 2) {
                outliers.add(candidates.get(memberIndices.get(0)).id());
                continue;
            }
            double groupSimSum = 0.0;
            int groupPairs = 0;
            for (int a = 0; a < memberIndices.size(); a++) {
                for (int b = a + 1; b < memberIndices.size(); b++) {
                    groupSimSum += pairSims[memberIndices.get(a)][memberIndices.get(b)];
                    groupPairs++;
                }
            }
            double avgGroupSim = groupPairs == 0 ? 0.0 : round3(groupSimSum / groupPairs);
            List<String> sharedKeywords = rankGroupKeywords(memberIndices, candidates);
            String label = buildSuggestedLabel(sharedKeywords, candidates.get(memberIndices.get(0)).title());
            List<String> memberIds = memberIndices.stream()
                    .map(idx -> candidates.get(idx).id())
                    .toList();
            rawGroups.add(new TopicCluster("", label, sharedKeywords, memberIds, avgGroupSim));
        }

        rawGroups.sort(Comparator
                .<TopicCluster>comparingInt(g -> g.memberIds().size()).reversed()
                .thenComparing(Comparator.comparingDouble(TopicCluster::avgSimilarity).reversed())
                .thenComparing(g -> g.memberIds().get(0)));

        List<TopicCluster> numberedGroups = new ArrayList<>(rawGroups.size());
        for (int i = 0; i < rawGroups.size(); i++) {
            TopicCluster g = rawGroups.get(i);
            numberedGroups.add(new TopicCluster(
                    "grp_" + (i + 1),
                    g.suggestedLabel(),
                    g.sharedKeywords(),
                    g.memberIds(),
                    g.avgSimilarity()
            ));
        }

        double avgAllPairs = totalPairs == 0 ? 1.0 : round3(totalSimSum / totalPairs);
        boolean allConnected = components.size() == 1;
        return new ClusterResult(List.copyOf(numberedGroups), List.copyOf(outliers), avgAllPairs, totalPairs, allConnected);
    }

    public static double round3(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    private static EventDocument resolveEventForExtraction(String title, String summary, EventDocument event) {
        if (event != null && event.title() != null && !event.title().isBlank()) {
            return event;
        }
        return new EventDocument(
                null, "tmp", "tmp", "", title != null ? title : "", summary, null,
                List.of(), List.of(), List.of(), List.of(), List.of(),
                0, 0, "passed", false, 0.0, null, null, EventDocument.CURRENT_SCHEMA_VERSION
        );
    }

    private static List<String> findSharedKeywords(CandidateFeatures a, CandidateFeatures b) {
        if (a.tokens().isEmpty() || b.tokens().isEmpty()) {
            return List.of();
        }
        List<String> shared = new ArrayList<>();
        for (String token : a.tokens()) {
            if (b.tokens().contains(token)) {
                String display = a.displayTokens().getOrDefault(token, b.displayTokens().getOrDefault(token, token));
                shared.add(display);
            }
        }
        return shared.size() > MAX_SHARED_KEYWORDS
                ? List.copyOf(shared.subList(0, MAX_SHARED_KEYWORDS))
                : List.copyOf(shared);
    }

    private static List<String> rankGroupKeywords(List<Integer> memberIndices, List<CandidateFeatures> candidates) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> display = new LinkedHashMap<>();
        for (int idx : memberIndices) {
            CandidateFeatures candidate = candidates.get(idx);
            for (String token : candidate.tokens()) {
                counts.merge(token, 1, Integer::sum);
                display.putIfAbsent(token, candidate.displayTokens().getOrDefault(token, token));
            }
        }
        return counts.entrySet().stream()
                .filter(e -> e.getValue() >= 2)
                .sorted(Comparator
                        .<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
                        .thenComparing(Comparator.<Map.Entry<String, Integer>>comparingInt(e -> e.getKey().length()).reversed()))
                .limit(MAX_SHARED_KEYWORDS)
                .map(e -> display.getOrDefault(e.getKey(), e.getKey()))
                .toList();
    }

    private static String buildSuggestedLabel(List<String> sharedKeywords, String fallbackTitle) {
        if (!sharedKeywords.isEmpty()) {
            int take = Math.min(3, sharedKeywords.size());
            return String.join(" · ", sharedKeywords.subList(0, take));
        }
        String sanitized = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                fallbackTitle == null ? "" : fallbackTitle.trim().replaceAll("\\s+", " ")
        );
        if (sanitized.isEmpty()) {
            return "相关主题组";
        }
        if (sanitized.length() <= MAX_FALLBACK_LABEL_LEN) {
            return sanitized;
        }
        return sanitized.substring(0, MAX_FALLBACK_LABEL_LEN).replaceAll("[\\s,，、:：;；\\-—·]+$", "").trim();
    }

    private static String formatTopKeywords(List<String> keywords, int max) {
        if (keywords.isEmpty()) {
            return "";
        }
        return String.join("、", keywords.subList(0, Math.min(max, keywords.size())));
    }

    private static final class UnionFind {
        private final int[] parent;
        private final int[] rank;

        UnionFind(int size) {
            this.parent = new int[size];
            this.rank = new int[size];
            for (int i = 0; i < size; i++) {
                parent[i] = i;
            }
        }

        int find(int x) {
            if (parent[x] != x) {
                parent[x] = find(parent[x]);
            }
            return parent[x];
        }

        void union(int a, int b) {
            int ra = find(a);
            int rb = find(b);
            if (ra == rb) {
                return;
            }
            if (rank[ra] < rank[rb]) {
                parent[ra] = rb;
            } else if (rank[ra] > rank[rb]) {
                parent[rb] = ra;
            } else {
                parent[rb] = ra;
                rank[ra]++;
            }
        }
    }
}
