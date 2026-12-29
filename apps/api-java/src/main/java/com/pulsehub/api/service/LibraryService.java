package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.LibraryExportRequest;
import com.pulsehub.api.api.dto.LibraryListResponse;
import com.pulsehub.api.api.dto.LibraryListResponse.FolderCount;
import com.pulsehub.api.api.dto.LibraryPatchRequest;
import com.pulsehub.api.api.dto.LibrarySaveRequest;
import com.pulsehub.api.api.dto.LibraryStatusResponse;
import com.pulsehub.api.api.dto.SavedEventItemResponse;
import com.pulsehub.api.api.dto.SavedEventItemResponse.EventSummary;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.SavedEventDocument;
import com.pulsehub.api.domain.SummaryStatus;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.SavedEventRepository;
import com.pulsehub.api.security.AuthenticatedUser;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * Manages the user's personal intelligence library ({@code saved_events}) with Fail-Closed
 * live event joins, input moderation, and cited topic-brief Markdown export.
 */
@Service
public class LibraryService {

    private static final int MAX_FOLDER_LEN = 32;
    private static final int MAX_TAGS = 10;
    private static final int MAX_TAG_LEN = 24;
    private static final int MAX_NOTE_LEN = 1000;
    private static final int MAX_PAGE_SIZE = 50;
    private static final DateTimeFormatter SHANGHAI_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm '(UTC+8)'").withZone(ZoneId.of("Asia/Shanghai"));

    private final SavedEventRepository savedEventRepository;
    private final EventRepository eventRepository;
    private final EventClusterRepository eventClusterRepository;
    private final QuotaService quotaService;
    private final ComplianceLexiconService complianceLexiconService;
    private final EffectivePlanService effectivePlanService;

    @Autowired
    public LibraryService(
            SavedEventRepository savedEventRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            ObjectProvider<QuotaService> quotaServiceProvider,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider,
            ObjectProvider<EffectivePlanService> effectivePlanServiceProvider
    ) {
        this(
                savedEventRepository,
                eventRepository,
                eventClusterRepository,
                quotaServiceProvider != null ? quotaServiceProvider.getIfAvailable() : null,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                effectivePlanServiceProvider != null ? effectivePlanServiceProvider.getIfAvailable() : null
        );
    }

    public LibraryService(
            SavedEventRepository savedEventRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            QuotaService quotaService,
            ComplianceLexiconService complianceLexiconService
    ) {
        this(savedEventRepository, eventRepository, eventClusterRepository, quotaService, complianceLexiconService, null);
    }

    public LibraryService(
            SavedEventRepository savedEventRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            QuotaService quotaService,
            ComplianceLexiconService complianceLexiconService,
            EffectivePlanService effectivePlanService
    ) {
        this.savedEventRepository = savedEventRepository;
        this.eventRepository = eventRepository;
        this.eventClusterRepository = eventClusterRepository;
        this.quotaService = quotaService;
        this.complianceLexiconService = complianceLexiconService;
        this.effectivePlanService = effectivePlanService;
    }

    public LibraryListResponse listLibrary(
            String userId,
            String folder,
            String q,
            String tag,
            boolean pinnedOnly,
            int page,
            int pageSize
    ) {
        int safePage = Math.max(1, page);
        int safePageSize = pageSize <= 0 ? 20 : Math.min(pageSize, MAX_PAGE_SIZE);
        List<SavedEventDocument> savedDocs = savedEventRepository.findByUserIdOrderByPinnedDescUpdatedAtDesc(userId);
        if (savedDocs == null || savedDocs.isEmpty()) {
            return new LibraryListResponse(List.of(), 0L, List.of(), List.of());
        }

        Set<String> eventIds = savedDocs.stream()
                .map(SavedEventDocument::eventId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, EventDocument> passedEvents = loadPassedEventsMap(eventIds);
        Map<String, EventClusterDocument> passedClusters = loadPassedClustersMap(eventIds);
        DynamicRulesSnapshot rules = dynamicRules();

        Map<String, Long> folderCounts = new LinkedHashMap<>();
        Set<String> allTags = new TreeSet<>();
        List<SavedEventItemResponse> visible = new ArrayList<>();

        String folderFilter = blankToNull(folder);
        String tagFilter = blankToNull(tag);
        String qFilter = blankToNull(q) != null ? q.trim().toLowerCase(Locale.ROOT) : null;

        for (SavedEventDocument doc : savedDocs) {
            EventDocument event = passedEvents.get(doc.eventId());
            EventClusterDocument cluster = passedClusters.get(doc.eventId());
            if ((event == null && cluster == null) || isBlocked(event, cluster, rules)) {
                // Fail-Closed: blocked/deleted events disappear automatically from personal library.
                continue;
            }
            String resolvedFolder = nonBlankOrDefault(doc.folder(), SavedEventDocument.DEFAULT_FOLDER);
            folderCounts.merge(resolvedFolder, 1L, Long::sum);
            List<String> tags = doc.tags() != null ? doc.tags() : List.of();
            allTags.addAll(tags);

            if (pinnedOnly && !doc.pinned()) {
                continue;
            }
            if (folderFilter != null && !folderFilter.equals(resolvedFolder)) {
                continue;
            }
            if (tagFilter != null && tags.stream().noneMatch(t -> t.equalsIgnoreCase(tagFilter))) {
                continue;
            }

            SavedEventItemResponse item = toItemResponse(doc, event, cluster);
            if (qFilter != null && !matchesQuery(item, qFilter)) {
                continue;
            }
            visible.add(item);
        }

        long total = visible.size();
        int fromIdx = (safePage - 1) * safePageSize;
        List<SavedEventItemResponse> pageItems = fromIdx >= visible.size()
                ? List.of()
                : visible.subList(fromIdx, Math.min(fromIdx + safePageSize, visible.size()));

        List<FolderCount> folders = folderCounts.entrySet().stream()
                .map(e -> new FolderCount(e.getKey(), e.getValue()))
                .toList();
        return new LibraryListResponse(List.copyOf(pageItems), total, folders, List.copyOf(allTags));
    }

    public LibraryStatusResponse getStatus(String userId, List<String> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) {
            return new LibraryStatusResponse(List.of());
        }
        List<String> cleaned = eventIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (cleaned.isEmpty()) {
            return new LibraryStatusResponse(List.of());
        }
        List<String> savedIds = savedEventRepository.findByUserIdAndEventIdIn(userId, cleaned).stream()
                .map(SavedEventDocument::eventId)
                .distinct()
                .toList();
        return new LibraryStatusResponse(savedIds);
    }

    public SavedEventItemResponse saveItem(String userId, LibrarySaveRequest request) {
        String eventId = request.eventId() == null ? "" : request.eventId().trim();
        if (eventId.isEmpty()) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "event_id is required");
        }
        DynamicRulesSnapshot rules = dynamicRules();
        EventDocument event = eventRepository.findByEventIdAndSafetyStatus(eventId, SafetyStatus.PASSED.getValue())
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .orElse(null);
        EventClusterDocument cluster = eventClusterRepository.findByClusterId(eventId)
                .filter(c -> SafetyStatus.isPassed(c.safetyStatus()))
                .orElse(null);
        if ((event == null && cluster == null) || isBlocked(event, cluster, rules)) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

        String folder = normalizeFolder(request.folder());
        List<String> tags = normalizeTags(request.tags());
        String note = normalizeNote(request.note());
        boolean pinned = Boolean.TRUE.equals(request.pinned());
        assertAnnotationsAllowed(folder, tags, note, rules);

        Instant now = Instant.now();
        Optional<SavedEventDocument> existingOpt = savedEventRepository.findByUserIdAndEventId(userId, eventId);
        SavedEventDocument saved;
        if (existingOpt.isPresent()) {
            SavedEventDocument existing = existingOpt.get();
            String nextFolder = request.folder() != null ? folder : nonBlankOrDefault(existing.folder(), SavedEventDocument.DEFAULT_FOLDER);
            List<String> nextTags = request.tags() != null ? tags : (existing.tags() != null ? existing.tags() : List.of());
            String nextNote = request.note() != null ? note : existing.note();
            boolean nextPinned = request.pinned() != null ? request.pinned() : existing.pinned();
            saved = savedEventRepository.save(existing.withUpdate(nextFolder, nextTags, nextNote, nextPinned, now));
        } else {
            String clusterId = event != null ? event.clusterId() : cluster.clusterId();
            String savedId = "sav_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            try {
                saved = savedEventRepository.save(new SavedEventDocument(
                        null, savedId, userId, eventId, clusterId, folder, tags, note, pinned,
                        now, now, SavedEventDocument.CURRENT_SCHEMA_VERSION
                ));
            } catch (DuplicateKeyException ex) {
                SavedEventDocument concurrent = savedEventRepository.findByUserIdAndEventId(userId, eventId)
                        .orElseThrow(() -> ex);
                saved = savedEventRepository.save(concurrent.withUpdate(folder, tags, note, pinned, now));
            }
        }
        return toItemResponse(saved, event, cluster);
    }

    public SavedEventItemResponse updateItem(String userId, String savedId, LibraryPatchRequest request) {
        SavedEventDocument existing = savedEventRepository.findBySavedIdAndUserId(savedId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "saved item not found"));
        DynamicRulesSnapshot rules = dynamicRules();

        String nextFolder = request.folder() != null
                ? normalizeFolder(request.folder())
                : nonBlankOrDefault(existing.folder(), SavedEventDocument.DEFAULT_FOLDER);
        List<String> nextTags = request.tags() != null
                ? normalizeTags(request.tags())
                : (existing.tags() != null ? existing.tags() : List.of());
        String nextNote = request.note() != null ? normalizeNote(request.note()) : existing.note();
        boolean nextPinned = request.pinned() != null ? request.pinned() : existing.pinned();

        assertAnnotationsAllowed(nextFolder, nextTags, nextNote, rules);

        SavedEventDocument saved = savedEventRepository.save(
                existing.withUpdate(nextFolder, nextTags, nextNote, nextPinned, Instant.now())
        );
        EventDocument event = eventRepository.findByEventIdAndSafetyStatus(saved.eventId(), SafetyStatus.PASSED.getValue())
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .orElse(null);
        EventClusterDocument cluster = eventClusterRepository.findByClusterId(saved.eventId())
                .filter(c -> SafetyStatus.isPassed(c.safetyStatus()))
                .orElse(null);
        if ((event == null && cluster == null) || isBlocked(event, cluster, rules)) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }
        return toItemResponse(saved, event, cluster);
    }

    public void deleteBySavedId(String userId, String savedId) {
        SavedEventDocument existing = savedEventRepository.findBySavedIdAndUserId(savedId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "saved item not found"));
        savedEventRepository.delete(existing);
    }

    public void deleteByEventId(String userId, String eventId) {
        savedEventRepository.findByUserIdAndEventId(userId, eventId)
                .ifPresent(savedEventRepository::delete);
    }

    public String exportMarkdown(AuthenticatedUser user, LibraryExportRequest request) {
        LibraryExportRequest req = request != null ? request : new LibraryExportRequest(List.of(), null, null);
        List<SavedEventDocument> allSaved = savedEventRepository.findByUserIdOrderByPinnedDescUpdatedAtDesc(user.userId());
        Set<String> idFilter = (req.savedIds() != null && !req.savedIds().isEmpty())
                ? req.savedIds().stream().filter(s -> s != null && !s.isBlank()).map(String::trim).collect(Collectors.toSet())
                : null;
        String folderFilter = blankToNull(req.folder());

        List<SavedEventDocument> selected = allSaved.stream()
                .filter(doc -> idFilter == null || idFilter.contains(doc.savedId()))
                .filter(doc -> folderFilter == null
                        || folderFilter.equals(nonBlankOrDefault(doc.folder(), SavedEventDocument.DEFAULT_FOLDER)))
                .toList();

        Set<String> eventIds = selected.stream().map(SavedEventDocument::eventId).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, EventDocument> passedEvents = loadPassedEventsMap(eventIds);
        Map<String, EventClusterDocument> passedClusters = loadPassedClustersMap(eventIds);
        DynamicRulesSnapshot rules = dynamicRules();

        List<ExportEntry> exportEntries = new ArrayList<>();
        for (SavedEventDocument doc : selected) {
            EventDocument event = passedEvents.get(doc.eventId());
            EventClusterDocument cluster = passedClusters.get(doc.eventId());
            if ((event == null && cluster == null) || isBlocked(event, cluster, rules)) {
                continue;
            }
            exportEntries.add(new ExportEntry(doc, event, cluster));
        }

        if (exportEntries.isEmpty()) {
            throw new PulseHubException(ErrorCode.NO_PASSED_EVENTS, "没有可导出的合规收藏事件");
        }
        // Charge EXPORTS quota strictly AFTER verifying at least one passed event is available.
        if (quotaService != null) {
            String effectivePlanTier = effectivePlanService != null
                    ? effectivePlanService.resolvePlanTier(user.userId(), user.planTier())
                    : user.planTier();
            quotaService.consume(user.userId(), effectivePlanTier, QuotaMetric.EXPORTS);
        }

        Map<String, List<ExportEntry>> entriesByFolder = new LinkedHashMap<>();
        for (ExportEntry entry : exportEntries) {
            String resolvedFolder = nonBlankOrDefault(entry.saved().folder(), SavedEventDocument.DEFAULT_FOLDER);
            entriesByFolder.computeIfAbsent(resolvedFolder, ignored -> new ArrayList<>()).add(entry);
        }
        boolean mixedFolderCollection = folderFilter == null
                && blankToNull(req.title()) == null
                && entriesByFolder.size() >= 2;

        String briefTitle = blankToNull(req.title()) != null
                ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(req.title().trim())
                : (folderFilter != null
                        ? folderFilter + " · 专题情报简报"
                        : (mixedFolderCollection ? "PulseHub 个人情报库汇编" : "PulseHub 个人情报库专题简报"));

        StringBuilder md = new StringBuilder();
        md.append("# ").append(briefTitle).append("\n\n");
        md.append("- **生成时间**：").append(SHANGHAI_FMT.format(Instant.now())).append("\n");
        md.append("- **收录事件**：").append(exportEntries.size()).append(" 条\n\n");

        if (mixedFolderCollection) {
            for (Map.Entry<String, List<ExportEntry>> group : entriesByFolder.entrySet()) {
                md.append("## 分组：")
                        .append(BuiltInSensitiveWordGuard.sanitizeLeaderNames(group.getKey()))
                        .append("\n\n");
                int index = 1;
                for (ExportEntry entry : group.getValue()) {
                    appendExportEntry(md, entry, "### ", index++, rules);
                }
            }
        } else {
            int index = 1;
            for (ExportEntry entry : exportEntries) {
                appendExportEntry(md, entry, "## ", index++, rules);
            }
        }

        md.append("---\n");
        md.append("_由 PulseHub 脉络智汇生成 · 基于公开多源报道整理并附原文出处，仅供参考，不构成投资建议。_\n");
        return md.toString();
    }

    private static void appendExportEntry(
            StringBuilder md,
            ExportEntry entry,
            String headingPrefix,
            int index,
            DynamicRulesSnapshot rules
    ) {
        SavedEventDocument doc = entry.saved();
        EventDocument event = entry.event();
        EventClusterDocument cluster = entry.cluster();
        String title = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                event != null && event.title() != null ? event.title() : cluster.representativeTitle()
        );
        String channelKey = event != null ? event.channelKey() : cluster.channelKey();
        String lead = event != null && event.summaryLead() != null
                ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(EditorialTextUtils.stripInlineCitations(event.summaryLead()))
                : "";

        md.append(headingPrefix).append(index).append(". ").append(title).append("\n\n");
        md.append("- **频道**：").append(EditorialTextUtils.channelDisplayName(channelKey));
        md.append(" · **分组**：").append(nonBlankOrDefault(doc.folder(), SavedEventDocument.DEFAULT_FOLDER));
        if (doc.tags() != null && !doc.tags().isEmpty()) {
            md.append(" · **标签**：").append(String.join("、", doc.tags()));
        }
        md.append("\n\n");
        if (!lead.isBlank()) {
            md.append(lead).append("\n\n");
        }
        if (event != null && event.keyMetrics() != null && !event.keyMetrics().isEmpty()) {
            md.append("**关键指标**\n");
            for (EventDocument.KeyMetric metric : event.keyMetrics()) {
                if (metric == null) {
                    continue;
                }
                md.append("- ").append(BuiltInSensitiveWordGuard.sanitizeLeaderNames(safe(metric.label())))
                        .append("：").append(BuiltInSensitiveWordGuard.sanitizeLeaderNames(safe(metric.value())));
                if (metric.context() != null && !metric.context().isBlank()) {
                    md.append("（").append(BuiltInSensitiveWordGuard.sanitizeLeaderNames(metric.context().trim())).append("）");
                }
                md.append("\n");
            }
            md.append("\n");
        }
        if (doc.note() != null && !doc.note().isBlank()) {
            md.append("> **个人批注**：").append(BuiltInSensitiveWordGuard.sanitizeLeaderNames(doc.note().trim())).append("\n\n");
        }
        if (event != null && event.citations() != null && !event.citations().isEmpty()) {
            md.append("**参考出处**\n");
            int cIdx = 1;
            for (EventDocument.Citation cite : event.citations()) {
                if (cite == null || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                        rules, cite.sourceName(), cite.title(), cite.verbatimQuote())) {
                    continue;
                }
                String citeTitle = BuiltInSensitiveWordGuard.sanitizeLeaderNames(safe(cite.title()));
                String srcName = BuiltInSensitiveWordGuard.sanitizeLeaderNames(safe(cite.sourceName()));
                if (cite.url() != null && !cite.url().isBlank()) {
                    md.append(cIdx++).append(". [").append(srcName.isEmpty() ? citeTitle : srcName)
                            .append("](").append(cite.url().trim()).append(") — ").append(citeTitle).append("\n");
                } else {
                    md.append(cIdx++).append(". ").append(srcName).append(" — ").append(citeTitle).append("\n");
                }
            }
            md.append("\n");
        }
    }

    private Map<String, EventDocument> loadPassedEventsMap(Set<String> eventIds) {
        if (eventIds.isEmpty()) {
            return Map.of();
        }
        return eventRepository.findByEventIdInAndSafetyStatus(eventIds, SafetyStatus.PASSED.getValue())
                .stream()
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .collect(Collectors.toMap(EventDocument::eventId, Function.identity(), (a, b) -> a));
    }

    private Map<String, EventClusterDocument> loadPassedClustersMap(Set<String> clusterIds) {
        if (clusterIds.isEmpty() || eventClusterRepository == null) {
            return Map.of();
        }
        return eventClusterRepository.findByClusterIdIn(clusterIds)
                .stream()
                .filter(c -> SafetyStatus.isPassed(c.safetyStatus()))
                .collect(Collectors.toMap(EventClusterDocument::clusterId, Function.identity(), (a, b) -> a));
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private static boolean isBlocked(
            EventDocument event,
            EventClusterDocument cluster,
            DynamicRulesSnapshot rules
    ) {
        if (cluster != null && BuiltInSensitiveWordGuard.hasHardBlockSignal(cluster.representativeTitle(), rules)) {
            return true;
        }
        if (event != null) {
            if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
                return true;
            }
            if (event.sourceNames() != null) {
                for (String src : event.sourceNames()) {
                    if (BuiltInSensitiveWordGuard.hasHardBlockSignal(src, rules)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void assertAnnotationsAllowed(
            String folder,
            List<String> tags,
            String note,
            DynamicRulesSnapshot rules
    ) {
        if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(folder, rules)) {
            throw new PulseHubException(
                    ErrorCode.CONTENT_MODERATION_BLOCKED,
                    "输入内容「收藏分组」包含受限或违规词汇，请修改后重试"
            );
        }
        if (tags != null) {
            for (String tag : tags) {
                if (BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(tag, rules)) {
                    throw new PulseHubException(
                            ErrorCode.CONTENT_MODERATION_BLOCKED,
                            "输入内容「收藏标签」包含受限或违规词汇，请修改后重试"
                    );
                }
            }
        }
        if (note != null && BuiltInSensitiveWordGuard.hasUserInputBlockedSignal(note, rules)) {
            throw new PulseHubException(
                    ErrorCode.CONTENT_MODERATION_BLOCKED,
                    "输入内容「个人批注」包含受限或违规词汇，请修改后重试"
            );
        }
    }

    private static SavedEventItemResponse toItemResponse(
            SavedEventDocument doc,
            EventDocument event,
            EventClusterDocument cluster
    ) {
        String eventId = event != null ? event.eventId() : cluster.clusterId();
        String clusterId = event != null ? event.clusterId() : cluster.clusterId();
        String title = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                event != null && event.title() != null ? event.title() : cluster.representativeTitle()
        );
        String summaryLead = event != null && event.summaryLead() != null
                ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.summaryLead())
                : null;
        String channelKey = event != null ? event.channelKey() : cluster.channelKey();
        double heatScore = event != null && event.heatScore() > 0 ? event.heatScore()
                : (cluster != null ? cluster.heatScore() : 0.0);
        int sourceCount = event != null && event.distinctSources() > 0 ? event.distinctSources()
                : (cluster != null ? cluster.distinctSources() : 0);
        List<String> sourceNames = (event != null && event.sourceNames() != null && !event.sourceNames().isEmpty())
                ? event.sourceNames()
                : (cluster != null && cluster.sourceNames() != null ? cluster.sourceNames() : List.of());
        String coverImage = (event != null && event.coverImageUrl() != null && !event.coverImageUrl().isBlank())
                ? event.coverImageUrl()
                : (cluster != null ? cluster.coverImageUrl() : null);
        Instant updatedAt = event != null && event.updatedAt() != null ? event.updatedAt()
                : (cluster != null ? cluster.updatedAt() : doc.updatedAt());
        String summaryStatus = cluster != null
                ? SummaryStatus.normalize(cluster.summaryStatus())
                : SummaryStatus.READY.getValue();

        return new SavedEventItemResponse(
                doc.savedId(),
                doc.eventId(),
                doc.clusterId(),
                nonBlankOrDefault(doc.folder(), SavedEventDocument.DEFAULT_FOLDER),
                doc.tags() != null ? doc.tags() : List.of(),
                doc.note() != null ? doc.note() : "",
                doc.pinned(),
                doc.createdAt(),
                doc.updatedAt(),
                new EventSummary(
                        eventId, clusterId, title, summaryLead, channelKey,
                        heatScore, sourceCount, sourceNames, coverImage, updatedAt, summaryStatus
                )
        );
    }

    private static boolean matchesQuery(SavedEventItemResponse item, String qLower) {
        if (containsIgnoreCase(item.event().title(), qLower)
                || containsIgnoreCase(item.event().summaryLead(), qLower)
                || containsIgnoreCase(item.note(), qLower)
                || containsIgnoreCase(item.folder(), qLower)) {
            return true;
        }
        return item.tags().stream().anyMatch(t -> containsIgnoreCase(t, qLower));
    }

    private static boolean containsIgnoreCase(String text, String qLower) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(qLower);
    }

    private static String normalizeFolder(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return SavedEventDocument.DEFAULT_FOLDER;
        }
        if (value.length() > MAX_FOLDER_LEN) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "folder must be at most " + MAX_FOLDER_LEN + " characters");
        }
        return value;
    }

    private static List<String> normalizeTags(List<String> rawTags) {
        if (rawTags == null || rawTags.isEmpty()) {
            return List.of();
        }
        List<String> cleaned = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : rawTags) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String tag = raw.trim();
            if (tag.length() > MAX_TAG_LEN) {
                throw new PulseHubException(ErrorCode.BAD_REQUEST, "each tag must be at most " + MAX_TAG_LEN + " characters");
            }
            if (seen.add(tag.toLowerCase(Locale.ROOT))) {
                cleaned.add(tag);
            }
            if (cleaned.size() >= MAX_TAGS) {
                break;
            }
        }
        return List.copyOf(cleaned);
    }

    private static String normalizeNote(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_NOTE_LEN) {
            throw new PulseHubException(ErrorCode.BAD_REQUEST, "note must be at most " + MAX_NOTE_LEN + " characters");
        }
        return trimmed;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static String nonBlankOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private record ExportEntry(SavedEventDocument saved, EventDocument event, EventClusterDocument cluster) {
    }
}
