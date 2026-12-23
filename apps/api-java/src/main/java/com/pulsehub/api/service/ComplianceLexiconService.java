package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminComplianceRuleCreateRequest;
import com.pulsehub.api.api.dto.AdminComplianceRuleItem;
import com.pulsehub.api.api.dto.AdminComplianceRuleListResponse;
import com.pulsehub.api.api.dto.AdminComplianceRulePatchRequest;
import com.pulsehub.api.api.dto.AdminComplianceSummaryResponse;
import com.pulsehub.api.api.dto.AdminComplianceTestResponse;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicTermPattern;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.FinancePhrase;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.InspectionResult;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.SensitiveMatch;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.SensitiveWordRuleDocument;
import com.pulsehub.api.repository.SensitiveWordRuleRepository;
import com.pulsehub.api.service.AdminGovernanceService.AdminActor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Manages dynamic {@code sensitive_word_rules} with a 30-second in-memory cache,
 * combined with {@link BuiltInSensitiveWordGuard} (built-in Tier-1 rules can never
 * be weakened by dynamic {@code allow_context} entries).
 */
@Service
public class ComplianceLexiconService {

    private static final Logger log = LoggerFactory.getLogger(ComplianceLexiconService.class);
    private static final long CACHE_TTL_MILLIS = 30_000L;
    private static final Set<String> VALID_RULE_TYPES = Set.of(
            SensitiveWordRuleDocument.RULE_TYPE_BLOCK,
            SensitiveWordRuleDocument.RULE_TYPE_ALLOW_CONTEXT,
            SensitiveWordRuleDocument.RULE_TYPE_FINANCE_ADVICE
    );

    private final SensitiveWordRuleRepository ruleRepository;
    private final MongoTemplate mongoTemplate;
    private final AdminAuditLogService auditLogService;
    private volatile CachedSnapshot cachedSnapshot;

    @Autowired
    public ComplianceLexiconService(
            ObjectProvider<SensitiveWordRuleRepository> ruleRepositoryProvider,
            ObjectProvider<MongoTemplate> mongoTemplateProvider,
            ObjectProvider<AdminAuditLogService> auditLogServiceProvider
    ) {
        this(
                ruleRepositoryProvider != null ? ruleRepositoryProvider.getIfAvailable() : null,
                mongoTemplateProvider != null ? mongoTemplateProvider.getIfAvailable() : null,
                auditLogServiceProvider != null ? auditLogServiceProvider.getIfAvailable() : null
        );
    }

    public ComplianceLexiconService(
            SensitiveWordRuleRepository ruleRepository,
            MongoTemplate mongoTemplate,
            AdminAuditLogService auditLogService
    ) {
        this.ruleRepository = ruleRepository;
        this.mongoTemplate = mongoTemplate;
        this.auditLogService = auditLogService;
    }

    public void invalidateCache() {
        cachedSnapshot = null;
    }

    public DynamicRulesSnapshot getDynamicRulesSnapshot() {
        if (ruleRepository == null) {
            return DynamicRulesSnapshot.EMPTY;
        }
        long now = System.currentTimeMillis();
        CachedSnapshot current = cachedSnapshot;
        if (current != null && now < current.expiresAtMillis()) {
            return current.snapshot();
        }
        try {
            List<SensitiveWordRuleDocument> enabledRules = ruleRepository.findByEnabledTrue();
            DynamicRulesSnapshot compiled = compileSnapshot(enabledRules);
            cachedSnapshot = new CachedSnapshot(compiled, now + CACHE_TTL_MILLIS);
            return compiled;
        } catch (Exception ex) {
            log.warn("Failed to load dynamic sensitive_word_rules; using built-in lexicon only: {}", ex.getMessage());
            return current != null ? current.snapshot() : DynamicRulesSnapshot.EMPTY;
        }
    }

    public boolean hasHardBlockSignal(String text) {
        return BuiltInSensitiveWordGuard.hasHardBlockSignal(text, getDynamicRulesSnapshot());
    }

    public boolean hasAnyHardBlockSignal(String... texts) {
        if (texts == null) {
            return false;
        }
        DynamicRulesSnapshot snapshot = getDynamicRulesSnapshot();
        return BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(snapshot, texts);
    }

    public boolean hasUserInputBlockedSignal(String text) {
        return BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(text, getDynamicRulesSnapshot());
    }

    public boolean hasAnyUserInputBlockedSignal(String... texts) {
        if (texts == null) {
            return false;
        }
        DynamicRulesSnapshot snapshot = getDynamicRulesSnapshot();
        return BuiltInSensitiveWordGuard.hasAnyUserInputBlockedSignal(snapshot, texts);
    }

    public Optional<SensitiveMatch> findHardBlockMatch(String text) {
        return BuiltInSensitiveWordGuard.findHardBlockMatch(text, getDynamicRulesSnapshot());
    }

    public List<String> findInvestmentAdviceMatches(String text) {
        return BuiltInSensitiveWordGuard.findInvestmentAdviceMatches(text, getDynamicRulesSnapshot());
    }

    public boolean hasInvestmentAdviceSignal(String text) {
        return BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(text, getDynamicRulesSnapshot());
    }

    public String sanitizeLeaderNames(String text) {
        return BuiltInSensitiveWordGuard.sanitizeLeaderNames(text);
    }

    public InspectionResult inspect(String text) {
        return BuiltInSensitiveWordGuard.inspect(text, getDynamicRulesSnapshot());
    }

    public void assertTextAllowed(String text, String fieldLabel) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (hasUserInputBlockedSignal(text)) {
            throw new PulseHubException(
                    ErrorCode.CONTENT_MODERATION_BLOCKED,
                    "输入内容「" + fieldLabel + "」包含受限或违规词汇，请修改后重试"
            );
        }
    }

    public void assertListAllowed(List<String> items, String fieldLabel) {
        if (items == null || items.isEmpty()) {
            return;
        }
        for (String item : items) {
            assertTextAllowed(item, fieldLabel);
        }
    }

    public AdminComplianceSummaryResponse getSummary() {
        long blockCount = 0;
        long allowCount = 0;
        long financeCount = 0;
        if (ruleRepository != null) {
            List<SensitiveWordRuleDocument> all = ruleRepository.findAll();
            if (all != null) {
                for (SensitiveWordRuleDocument rule : all) {
                    if (rule == null) {
                        continue;
                    }
                    String type = rule.ruleType();
                    if (SensitiveWordRuleDocument.RULE_TYPE_BLOCK.equals(type)) {
                        blockCount++;
                    } else if (SensitiveWordRuleDocument.RULE_TYPE_ALLOW_CONTEXT.equals(type)) {
                        allowCount++;
                    } else if (SensitiveWordRuleDocument.RULE_TYPE_FINANCE_ADVICE.equals(type)) {
                        financeCount++;
                    }
                }
            }
        }
        long total = blockCount + allowCount + financeCount;
        return new AdminComplianceSummaryResponse(
                BuiltInSensitiveWordGuard.lexiconVersion(),
                BuiltInSensitiveWordGuard.builtinTier1Count(),
                BuiltInSensitiveWordGuard.builtinCategoryCounts(),
                BuiltInSensitiveWordGuard.builtinLeaderCount(),
                BuiltInSensitiveWordGuard.builtinFinanceRuleCount(),
                new AdminComplianceSummaryResponse.DynamicCounts(blockCount, allowCount, financeCount, total)
        );
    }

    public AdminComplianceRuleListResponse listRules(
            String ruleType,
            String category,
            String q,
            Boolean enabled
    ) {
        List<SensitiveWordRuleDocument> docs;
        if (mongoTemplate != null) {
            List<Criteria> filters = new ArrayList<>();
            if (ruleType != null && !ruleType.isBlank()) {
                filters.add(Criteria.where("rule_type").is(validateRuleType(ruleType)));
            }
            if (category != null && !category.isBlank()) {
                filters.add(Criteria.where("category").is(category.trim()));
            }
            if (enabled != null) {
                filters.add(Criteria.where("enabled").is(enabled));
            }
            if (q != null && !q.isBlank()) {
                String pattern = java.util.regex.Pattern.quote(q.trim());
                filters.add(new Criteria().orOperator(
                        Criteria.where("term").regex(pattern, "i"),
                        Criteria.where("note").regex(pattern, "i")
                ));
            }
            Query query = new Query();
            if (!filters.isEmpty()) {
                Criteria combined = filters.size() == 1
                        ? filters.get(0)
                        : new Criteria().andOperator(filters.toArray(new Criteria[0]));
                query.addCriteria(combined);
            }
            query.with(Sort.by(Sort.Order.desc("updated_at"), Sort.Order.desc("created_at")));
            docs = mongoTemplate.find(query, SensitiveWordRuleDocument.class);
        } else if (ruleRepository != null) {
            String typeFilter = (ruleType != null && !ruleType.isBlank()) ? validateRuleType(ruleType) : null;
            String catFilter = (category != null && !category.isBlank()) ? category.trim() : null;
            String qFilter = (q != null && !q.isBlank()) ? q.trim().toLowerCase(Locale.ROOT) : null;
            docs = ruleRepository.findAll().stream()
                    .filter(r -> typeFilter == null || typeFilter.equals(r.ruleType()))
                    .filter(r -> catFilter == null || catFilter.equals(r.category()))
                    .filter(r -> enabled == null || enabled.equals(r.enabled()))
                    .filter(r -> qFilter == null
                            || (r.term() != null && r.term().toLowerCase(Locale.ROOT).contains(qFilter))
                            || (r.note() != null && r.note().toLowerCase(Locale.ROOT).contains(qFilter)))
                    .sorted(Comparator.comparing(
                            SensitiveWordRuleDocument::updatedAt,
                            Comparator.nullsLast(Comparator.reverseOrder())
                    ))
                    .toList();
        } else {
            docs = List.of();
        }

        List<AdminComplianceRuleItem> items = (docs == null ? List.<SensitiveWordRuleDocument>of() : docs)
                .stream()
                .map(ComplianceLexiconService::toRuleItem)
                .toList();
        return new AdminComplianceRuleListResponse(items, items.size());
    }

    public AdminComplianceRuleItem createRule(AdminComplianceRuleCreateRequest request, AdminActor actor) {
        if (ruleRepository == null) {
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "compliance rule store unavailable");
        }
        String term = request.term() == null ? "" : request.term().trim();
        if (term.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "term must not be blank");
        }
        String ruleType = validateRuleType(request.ruleType());
        String category = normalizeCategory(request.category(), ruleType);
        boolean enabled = request.enabled() == null || request.enabled();
        String note = normalizeOptionalNote(request.note());

        if (ruleRepository.findByTermAndRuleType(term, ruleType).isPresent()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "相同词条与规则类型已存在");
        }

        Instant now = Instant.now();
        String ruleId = "swr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String createdBy = (actor != null && actor.user() != null && actor.user().userId() != null)
                ? actor.user().userId()
                : "admin";
        SensitiveWordRuleDocument saved;
        try {
            saved = ruleRepository.save(new SensitiveWordRuleDocument(
                    null,
                    ruleId,
                    term,
                    ruleType,
                    category,
                    enabled,
                    note,
                    createdBy,
                    now,
                    now,
                    SensitiveWordRuleDocument.CURRENT_SCHEMA_VERSION
            ));
        } catch (DuplicateKeyException ex) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "相同词条与规则类型已存在");
        }

        invalidateCache();
        recordAudit(
                actor,
                "compliance.rule.create",
                saved.ruleId(),
                null,
                ruleAuditSnapshot(saved)
        );
        return toRuleItem(saved);
    }

    public AdminComplianceRuleItem updateRule(
            String ruleId,
            AdminComplianceRulePatchRequest request,
            AdminActor actor
    ) {
        if (ruleRepository == null) {
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "compliance rule store unavailable");
        }
        String normalizedId = requireNonBlank(ruleId, "rule_id");
        if (request == null || (request.enabled() == null && request.category() == null && request.note() == null)) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "at least one field must be provided");
        }
        SensitiveWordRuleDocument existing = ruleRepository.findByRuleId(normalizedId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "compliance rule not found"));

        boolean nextEnabled = request.enabled() != null ? request.enabled() : existing.enabled();
        String nextCategory = request.category() != null
                ? normalizeCategory(request.category(), existing.ruleType())
                : existing.category();
        String nextNote = request.note() != null
                ? normalizeOptionalNote(request.note())
                : existing.note();

        Map<String, Object> before = ruleAuditSnapshot(existing);
        SensitiveWordRuleDocument saved = ruleRepository.save(
                existing.withUpdate(nextEnabled, nextCategory, nextNote, Instant.now())
        );

        invalidateCache();
        recordAudit(actor, "compliance.rule.update", saved.ruleId(), before, ruleAuditSnapshot(saved));
        return toRuleItem(saved);
    }

    public void deleteRule(String ruleId, AdminActor actor) {
        if (ruleRepository == null) {
            throw new PulseHubException(ErrorCode.DEPENDENCY_UNAVAILABLE, "compliance rule store unavailable");
        }
        String normalizedId = requireNonBlank(ruleId, "rule_id");
        SensitiveWordRuleDocument existing = ruleRepository.findByRuleId(normalizedId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "compliance rule not found"));
        Map<String, Object> before = ruleAuditSnapshot(existing);
        ruleRepository.delete(existing);
        invalidateCache();
        recordAudit(actor, "compliance.rule.delete", normalizedId, before, Map.of("deleted", true));
    }

    public AdminComplianceTestResponse testText(String text) {
        InspectionResult result = inspect(text == null ? "" : text);
        List<AdminComplianceTestResponse.HardBlockHit> hits = result.hardBlockMatches().stream()
                .map(m -> new AdminComplianceTestResponse.HardBlockHit(m.term(), m.category(), m.source()))
                .toList();
        return new AdminComplianceTestResponse(
                result.blocked(),
                result.action(),
                hits,
                result.financeAdviceMatches(),
                result.leaderMentions(),
                result.sanitizedText()
        );
    }

    private static DynamicRulesSnapshot compileSnapshot(List<SensitiveWordRuleDocument> rules) {
        if (rules == null || rules.isEmpty()) {
            return DynamicRulesSnapshot.EMPTY;
        }
        List<DynamicTermPattern> blockRules = new ArrayList<>();
        List<String> allowContexts = new ArrayList<>();
        List<FinancePhrase> financePhrases = new ArrayList<>();

        for (SensitiveWordRuleDocument rule : rules) {
            if (rule == null || !rule.enabled() || rule.term() == null || rule.term().isBlank()) {
                continue;
            }
            switch (rule.ruleType()) {
                case SensitiveWordRuleDocument.RULE_TYPE_BLOCK -> {
                    DynamicTermPattern compiled = BuiltInSensitiveWordGuard.compileDynamicBlockTerm(
                            rule.term(), rule.category()
                    );
                    if (compiled != null) {
                        blockRules.add(compiled);
                    }
                }
                case SensitiveWordRuleDocument.RULE_TYPE_ALLOW_CONTEXT -> {
                    String norm = BuiltInSensitiveWordGuard.normalizeForMatch(rule.term());
                    if (!norm.isEmpty()) {
                        allowContexts.add(norm);
                    }
                }
                case SensitiveWordRuleDocument.RULE_TYPE_FINANCE_ADVICE -> {
                    FinancePhrase compiled = BuiltInSensitiveWordGuard.compileFinancePhrase(rule.term());
                    if (compiled != null) {
                        financePhrases.add(compiled);
                    }
                }
                default -> {
                    // Ignore unknown rule types safely
                }
            }
        }
        allowContexts.sort(Comparator.comparingInt(String::length).reversed());
        return new DynamicRulesSnapshot(
                List.copyOf(blockRules),
                List.copyOf(allowContexts),
                List.copyOf(financePhrases)
        );
    }

    private void recordAudit(
            AdminActor actor,
            String action,
            String targetId,
            Map<String, Object> before,
            Map<String, Object> after
    ) {
        if (auditLogService == null) {
            return;
        }
        auditLogService.record(new AdminAuditLogService.AuditEntryInput(
                actor != null ? actor.user() : null,
                actor != null ? actor.ip() : null,
                action,
                "compliance_rule",
                targetId,
                null,
                before,
                after
        ));
    }

    private static Map<String, Object> ruleAuditSnapshot(SensitiveWordRuleDocument rule) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("rule_id", rule.ruleId());
        map.put("rule_type", rule.ruleType());
        map.put("category", rule.category());
        map.put("enabled", rule.enabled());
        return map;
    }

    private static AdminComplianceRuleItem toRuleItem(SensitiveWordRuleDocument doc) {
        return new AdminComplianceRuleItem(
                doc.ruleId(),
                doc.term(),
                doc.ruleType(),
                doc.category(),
                doc.enabled(),
                doc.note(),
                doc.createdBy(),
                doc.createdAt(),
                doc.updatedAt()
        );
    }

    private static String validateRuleType(String raw) {
        String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!VALID_RULE_TYPES.contains(normalized)) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "rule_type must be one of: block, allow_context, finance_advice"
            );
        }
        return normalized;
    }

    private static String normalizeCategory(String raw, String ruleType) {
        if (raw == null || raw.isBlank()) {
            return switch (ruleType) {
                case SensitiveWordRuleDocument.RULE_TYPE_ALLOW_CONTEXT -> "allow_context";
                case SensitiveWordRuleDocument.RULE_TYPE_FINANCE_ADVICE -> "finance_advice";
                default -> "custom";
            };
        }
        return raw.trim();
    }

    private static String normalizeOptionalNote(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }

    private static String requireNonBlank(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, field + " must not be blank");
        }
        return raw.trim();
    }

    private record CachedSnapshot(DynamicRulesSnapshot snapshot, long expiresAtMillis) {
    }
}
