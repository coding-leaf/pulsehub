package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.RadarPreviewRequest;
import com.pulsehub.api.api.dto.RadarPreviewResponse;
import com.pulsehub.api.api.dto.RadarPreviewResponse.PreviewMatch;
import com.pulsehub.api.api.dto.RadarTemplateDto;
import com.pulsehub.api.api.dto.RadarTemplateListResponse;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SafetyStatus;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Provides curated starter radar templates and Fail-Closed lexical dry-run previews
 * against recent passed events (including exclude keywords and source allow/deny filters).
 */
@Service
public class RadarPreviewService {

    private static final double DEFAULT_MIN_SCORE = 0.62;
    private static final int DEFAULT_HOURS = 168;
    private static final int MAX_HOURS = 720;
    private static final int DEFAULT_LIMIT = 12;
    private static final int MAX_LIMIT = 30;
    private static final int MAX_CANDIDATE_EVENTS = 200;

    private static final List<RadarTemplateDto> STARTER_TEMPLATES = List.of(
            new RadarTemplateDto(
                    "tpl_ai_compute",
                    "AI 大模型与算力前沿",
                    "追踪基础大模型发布、开源迭代、推理芯片与云端算力扩张动向。",
                    "科技",
                    "关注生成式AI大模型发布、开源权重更新、GPU算力芯片与推理成本变化",
                    List.of("大模型", "算力", "开源模型", "推理芯片"),
                    List.of("DeepSeek", "OpenAI", "英伟达"),
                    List.of("ai_tech", "business_industry"),
                    0.62,
                    true,
                    "08:00"
            ),
            new RadarTemplateDto(
                    "tpl_semiconductor",
                    "半导体与芯片产业链",
                    "覆盖先进制程、存储芯片、设备材料与晶圆代工产能动态。",
                    "科技",
                    "追踪晶圆代工、先进制程、HBM存储芯片、光刻设备与半导体供应链变化",
                    List.of("半导体", "晶圆代工", "HBM", "光刻机"),
                    List.of("台积电", "ASML", "中芯国际"),
                    List.of("ai_tech", "business_industry"),
                    0.62,
                    true,
                    "08:30"
            ),
            new RadarTemplateDto(
                    "tpl_macro_policy",
                    "宏观政策与货币动向",
                    "跟踪央行利率决议、通胀指标、财政预算及重要宏观经济政策。",
                    "宏观",
                    "关注央行利率政策、降息加息预期、CPI与PCE通胀指标及财政支持政策",
                    List.of("降息", "通胀", "货币政策", "核心PCE"),
                    List.of("美联储", "央行", "财政部"),
                    List.of("policy_macro", "business_industry"),
                    0.62,
                    true,
                    "07:30"
            ),
            new RadarTemplateDto(
                    "tpl_ev_autonomy",
                    "新能源汽车与智能驾驶",
                    "聚焦动力电池突破、端到端智驾落地、新车型交付与出海布局。",
                    "产业",
                    "追踪新能源汽车销量交付、固态电池、自动驾驶方案落地与海外工厂布局",
                    List.of("新能源汽车", "自动驾驶", "动力电池", "固态电池"),
                    List.of("比亚迪", "特斯拉", "宁德时代"),
                    List.of("business_industry", "ai_tech"),
                    0.62,
                    false,
                    "08:00"
            ),
            new RadarTemplateDto(
                    "tpl_tech_earnings",
                    "重点科技公司财报与并购",
                    "监测头部科技企业季度业绩、资本开支指引与重大战略并购。",
                    "商业",
                    "追踪头部科技企业季度财报营收、云计算增速、资本开支指引与并购交易",
                    List.of("财报", "资本开支", "并购", "云计算"),
                    List.of("微软", "谷歌", "苹果", "阿里巴巴"),
                    List.of("business_industry", "ai_tech"),
                    0.62,
                    false,
                    "09:00"
            ),
            new RadarTemplateDto(
                    "tpl_geo_supply",
                    "全球地缘与供应链风险",
                    "关注贸易关税调整、出口管制、关键航道与大宗商品供应链波动。",
                    "全球",
                    "追踪国际贸易关税、出口管制措施、航运通道安全与能源供应链扰动",
                    List.of("关税", "出口管制", "供应链", "大宗商品"),
                    List.of("欧盟", "WTO"),
                    List.of("world_affairs", "policy_macro"),
                    0.62,
                    true,
                    "08:00"
            )
    );

    private final MongoTemplate mongoTemplate;
    private final ComplianceLexiconService complianceLexiconService;

    @Autowired
    public RadarPreviewService(
            ObjectProvider<MongoTemplate> mongoTemplateProvider,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                mongoTemplateProvider != null ? mongoTemplateProvider.getIfAvailable() : null,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null
        );
    }

    public RadarPreviewService(MongoTemplate mongoTemplate, ComplianceLexiconService complianceLexiconService) {
        this.mongoTemplate = mongoTemplate;
        this.complianceLexiconService = complianceLexiconService;
    }

    public RadarTemplateListResponse listTemplates() {
        return new RadarTemplateListResponse(STARTER_TEMPLATES);
    }

    public RadarPreviewResponse preview(RadarPreviewRequest request) {
        RadarPreviewRequest req = request != null
                ? request
                : new RadarPreviewRequest(null, null, List.of(), List.of(), List.of(), null, null, null);

        DynamicRulesSnapshot rules = complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
        assertPreviewInputAllowed(req, rules);

        double minScore = req.minMatchScore() != null
                ? Math.max(0.40, Math.min(0.95, req.minMatchScore()))
                : DEFAULT_MIN_SCORE;
        int hours = req.hours() != null
                ? Math.max(1, Math.min(MAX_HOURS, req.hours()))
                : DEFAULT_HOURS;
        int limit = req.limit() != null
                ? Math.max(1, Math.min(MAX_LIMIT, req.limit()))
                : DEFAULT_LIMIT;
        List<String> channelKeys = sanitizeList(req.channelKeys());
        List<String> excludeKeywords = sanitizeList(req.excludeKeywords());
        Set<String> includeSources = toLowerSet(req.includeSources());
        Set<String> excludeSources = toLowerSet(req.excludeSources());
        String semanticQuery = req.semanticQuery() != null ? req.semanticQuery().trim() : "";

        RadarTermAnalyzer.AnalysisResult analyzed = RadarTermAnalyzer.analyze(req.entities(), req.keywords());
        List<String> warnings = new ArrayList<>();

        if (analyzed.effectiveTerms().isEmpty()) {
            if (!analyzed.ignoredTerms().isEmpty()) {
                warnings.add("所有输入词条均被过滤为泛词、过短词或数字日期片段，请补充更具体的实体或关键词。");
            } else if (!semanticQuery.isEmpty()) {
                warnings.add("试跑预览基于词面规则（不含向量相似度），仅填写关注方向时可能命中为 0；实际启用雷达后会结合语义向量匹配。");
            } else {
                warnings.add("请至少填写关注对象、补充关键词或关注方向中的一项后再试跑预览。");
            }
        } else if (!semanticQuery.isEmpty()) {
            warnings.add("试跑预览使用词面与实体加权评分；雷达保存启用后将叠加语义向量匹配。");
        }

        List<EventDocument> candidates = fetchRecentPassedEvents(hours, channelKeys);

        int evaluatedCount = 0;
        List<PreviewMatch> matches = new ArrayList<>();

        for (EventDocument event : candidates) {
            if (event == null || !SafetyStatus.isPassed(event.safetyStatus()) || isEventBlocked(event, rules)) {
                continue;
            }
            evaluatedCount++;
            if (analyzed.effectiveTerms().isEmpty()) {
                continue;
            }

            if (!matchesSourceFilters(event, includeSources, excludeSources)) {
                continue;
            }

            String haystack = buildSearchableText(event);
            if (matchesAnyExcludeKeyword(haystack, excludeKeywords)) {
                continue;
            }

            List<String> matchedEntities = new ArrayList<>();
            for (String entity : analyzed.effectiveEntities()) {
                if (RadarTermAnalyzer.containsTerm(haystack, entity)) {
                    matchedEntities.add(entity);
                }
            }
            List<String> matchedKeywords = new ArrayList<>();
            for (String keyword : analyzed.effectiveKeywords()) {
                if (RadarTermAnalyzer.containsTerm(haystack, keyword)) {
                    matchedKeywords.add(keyword);
                }
            }
            int totalHits = matchedEntities.size() + matchedKeywords.size();
            if (totalHits == 0) {
                continue;
            }

            double lexicalScore = RadarTermAnalyzer.computeDegradedScore(
                    matchedEntities.size(), matchedKeywords.size()
            );
            if (lexicalScore < minScore) {
                continue;
            }

            List<String> allMatched = new ArrayList<>(totalHits);
            allMatched.addAll(matchedEntities);
            allMatched.addAll(matchedKeywords);
            List<String> sanitizedMatched = allMatched.stream()
                    .map(BuiltInSensitiveWordGuard::sanitizeLeaderNames)
                    .toList();

            matches.add(new PreviewMatch(
                    event.eventId(),
                    event.clusterId(),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.title()),
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.summaryLead()),
                    event.channelKey(),
                    event.heatScore(),
                    event.updatedAt() != null ? event.updatedAt() : event.publishedAt(),
                    lexicalScore,
                    lexicalScore,
                    null,
                    sanitizedMatched,
                    RadarTermAnalyzer.formatMatchReason(matchedEntities, matchedKeywords)
            ));
        }

        matches.sort(Comparator
                .comparingDouble(PreviewMatch::matchScore)
                .thenComparingDouble(PreviewMatch::heatScore)
                .reversed());

        int matchedCount = matches.size();
        List<PreviewMatch> limitedMatches = matchedCount > limit ? matches.subList(0, limit) : matches;

        if (!analyzed.effectiveTerms().isEmpty() && matchedCount == 0 && evaluatedCount > 0) {
            warnings.add("近 " + hours + " 小时内共评估 " + evaluatedCount
                    + " 条合规事件，暂无达到阈值 " + String.format("%.2f", minScore)
                    + " 的命中项，可尝试补充同义词或适度下调匹配阈值。");
        }

        return new RadarPreviewResponse(
                evaluatedCount,
                matchedCount,
                analyzed.effectiveTerms(),
                analyzed.ignoredTerms(),
                List.copyOf(warnings),
                List.copyOf(limitedMatches)
        );
    }

    static boolean matchesSourceFilters(
            EventDocument event,
            Set<String> includeSourcesLower,
            Set<String> excludeSourcesLower
    ) {
        if (includeSourcesLower.isEmpty() && excludeSourcesLower.isEmpty()) {
            return true;
        }
        List<SourceEntry> entries = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        if (event.sourceMosaic() != null) {
            for (EventDocument.SourceMosaic mosaic : event.sourceMosaic()) {
                if (mosaic == null) {
                    continue;
                }
                String id = normalizeLower(mosaic.sourceId());
                String name = normalizeLower(mosaic.sourceName());
                if (!id.isEmpty() || !name.isEmpty()) {
                    entries.add(new SourceEntry(id, name));
                    if (!name.isEmpty()) {
                        seenNames.add(name);
                    }
                }
            }
        }
        if (event.sourceNames() != null) {
            for (String rawName : event.sourceNames()) {
                String name = normalizeLower(rawName);
                if (!name.isEmpty() && seenNames.add(name)) {
                    entries.add(new SourceEntry("", name));
                }
            }
        }
        if (entries.isEmpty()) {
            return includeSourcesLower.isEmpty();
        }

        // Multi-source protection: drop only if ALL sources are excluded (after filtering excluded ones, none remain).
        List<SourceEntry> remaining = new ArrayList<>();
        for (SourceEntry entry : entries) {
            boolean excluded = (!entry.id().isEmpty() && excludeSourcesLower.contains(entry.id()))
                    || (!entry.name().isEmpty() && excludeSourcesLower.contains(entry.name()));
            if (!excluded) {
                remaining.add(entry);
            }
        }
        if (remaining.isEmpty()) {
            return false;
        }
        if (includeSourcesLower.isEmpty()) {
            return true;
        }
        for (SourceEntry entry : remaining) {
            if ((!entry.id().isEmpty() && includeSourcesLower.contains(entry.id()))
                    || (!entry.name().isEmpty() && includeSourcesLower.contains(entry.name()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAnyExcludeKeyword(String haystack, List<String> excludeKeywords) {
        if (excludeKeywords == null || excludeKeywords.isEmpty()) {
            return false;
        }
        for (String term : excludeKeywords) {
            if (RadarTermAnalyzer.containsTerm(haystack, term)) {
                return true;
            }
        }
        return false;
    }

    private List<EventDocument> fetchRecentPassedEvents(int hours, List<String> channelKeys) {
        if (mongoTemplate == null) {
            return List.of();
        }
        Instant cutoff = Instant.now().minus(hours, ChronoUnit.HOURS);
        Criteria criteria = Criteria.where("safety_status").is(SafetyStatus.PASSED.getValue())
                .and("updated_at").gte(cutoff);
        if (!channelKeys.isEmpty()) {
            criteria = criteria.and("channel_key").in(channelKeys);
        }
        Query query = Query.query(criteria)
                .with(Sort.by(Sort.Order.desc("updated_at")))
                .limit(MAX_CANDIDATE_EVENTS);
        List<EventDocument> events = mongoTemplate.find(query, EventDocument.class);
        return events == null ? List.of() : events;
    }

    private static boolean isEventBlocked(EventDocument event, DynamicRulesSnapshot rules) {
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
            return true;
        }
        if (event.sourceNames() != null) {
            for (String source : event.sourceNames()) {
                if (BuiltInSensitiveWordGuard.hasHardBlockSignal(source, rules)) {
                    return true;
                }
            }
        }
        if (event.keyMetrics() != null) {
            for (EventDocument.KeyMetric metric : event.keyMetrics()) {
                if (metric != null && BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                        rules, metric.label(), metric.value(), metric.context())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String buildSearchableText(EventDocument event) {
        StringBuilder sb = new StringBuilder();
        if (event.title() != null) {
            sb.append(event.title()).append(' ');
        }
        if (event.summaryLead() != null) {
            sb.append(event.summaryLead()).append(' ');
        }
        if (event.keyMetrics() != null) {
            for (EventDocument.KeyMetric metric : event.keyMetrics()) {
                if (metric == null) {
                    continue;
                }
                if (metric.label() != null) {
                    sb.append(metric.label()).append(' ');
                }
                if (metric.value() != null) {
                    sb.append(metric.value()).append(' ');
                }
                if (metric.context() != null) {
                    sb.append(metric.context()).append(' ');
                }
            }
        }
        return sb.toString();
    }

    private static void assertPreviewInputAllowed(RadarPreviewRequest req, DynamicRulesSnapshot rules) {
        if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(req.name(), rules)
                || BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(req.semanticQuery(), rules)) {
            throw new PulseHubException(
                    ErrorCode.CONTENT_MODERATION_BLOCKED,
                    "输入内容包含受限或违规词汇，请修改后重试"
            );
        }
        assertListAllowed(req.keywords(), rules);
        assertListAllowed(req.entities(), rules);
        assertListAllowed(req.excludeKeywords(), rules);
    }

    private static void assertListAllowed(List<String> items, DynamicRulesSnapshot rules) {
        if (items == null) {
            return;
        }
        for (String item : items) {
            if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(item, rules)) {
                throw new PulseHubException(
                        ErrorCode.CONTENT_MODERATION_BLOCKED,
                        "输入内容包含受限或违规词汇，请修改后重试"
                );
            }
        }
    }

    private static List<String> sanitizeList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream()
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
    }

    private static Set<String> toLowerSet(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<String> result = new HashSet<>();
        for (String item : raw) {
            String normalized = normalizeLower(item);
            if (!normalized.isEmpty()) {
                result.add(normalized);
            }
        }
        return result;
    }

    private static String normalizeLower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private record SourceEntry(String id, String name) {
    }
}
