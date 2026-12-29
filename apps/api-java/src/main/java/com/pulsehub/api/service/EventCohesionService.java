package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.CohesionDtos.CohesionCheckRequest;
import com.pulsehub.api.api.dto.CohesionDtos.CohesionCheckResponse;
import com.pulsehub.api.api.dto.CohesionDtos.CohesionGroupSummary;
import com.pulsehub.api.api.dto.CohesionDtos.LibraryGroupItem;
import com.pulsehub.api.api.dto.CohesionDtos.LibraryGroupSummary;
import com.pulsehub.api.api.dto.CohesionDtos.LibraryGroupsResponse;
import com.pulsehub.api.api.dto.CohesionDtos.LibrarySuggestionsResponse;
import com.pulsehub.api.api.dto.CohesionDtos.LibraryTopicGroup;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.SavedEventDocument;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.SavedEventRepository;
import com.pulsehub.api.service.EventCohesionScorer.CandidateFeatures;
import com.pulsehub.api.service.EventCohesionScorer.CandidateInput;
import com.pulsehub.api.service.EventCohesionScorer.ClusterResult;
import com.pulsehub.api.service.EventCohesionScorer.PairScore;
import com.pulsehub.api.service.EventCohesionScorer.TopicCluster;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Orchestrates zero-LLM event cohesion checks, smart personal-library topic grouping,
 * and save-time folder/tag suggestions. Strictly Fail-Closed: only {@code safety_status == "passed"}
 * and hard-block-clean events are ever exposed or used in scoring.
 */
@Service
public class EventCohesionService {

    private static final int MAX_COHESION_EVENT_IDS = 12;
    private static final double HIGH_COHESION_THRESHOLD = 0.55;
    private static final int MAX_SUGGESTED_TAGS = 5;

    private static final String WARNING_PARTIAL =
            "所选事件包含多个关联主题与独立事件，建议按专题分组分别分析，或留意报告中的分议题并列呈现。";
    private static final String WARNING_LOW =
            "所选事件之间关联度较低，缺乏共同事件脉络，强行合并分析可能分散重点，建议缩小选材范围或分议题生成。";

    private final SavedEventRepository savedEventRepository;
    private final EventRepository eventRepository;
    private final EventClusterRepository eventClusterRepository;
    private final ComplianceLexiconService complianceLexiconService;

    @Autowired
    public EventCohesionService(
            SavedEventRepository savedEventRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                savedEventRepository,
                eventRepository,
                eventClusterRepository,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null
        );
    }

    public EventCohesionService(
            SavedEventRepository savedEventRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            ComplianceLexiconService complianceLexiconService
    ) {
        this.savedEventRepository = savedEventRepository;
        this.eventRepository = eventRepository;
        this.eventClusterRepository = eventClusterRepository;
        this.complianceLexiconService = complianceLexiconService;
    }

    public CohesionCheckResponse checkCohesion(CohesionCheckRequest request) {
        List<String> requestedIds = normalizeEventIds(request != null ? request.eventIds() : null);
        if (requestedIds.isEmpty() || requestedIds.size() > MAX_COHESION_EVENT_IDS) {
            throw new PulseHubException(
                    ErrorCode.BAD_REQUEST,
                    "event_ids 需包含 1 至 " + MAX_COHESION_EVENT_IDS + " 个有效事件 ID"
            );
        }

        DynamicRulesSnapshot rules = dynamicRules();
        Map<String, EventDocument> passedEvents = loadPassedEventsMap(new LinkedHashSet<>(requestedIds));
        Set<String> clusterLookupIds = new LinkedHashSet<>(requestedIds);
        for (EventDocument ev : passedEvents.values()) {
            if (ev.clusterId() != null && !ev.clusterId().isBlank()) {
                clusterLookupIds.add(ev.clusterId());
            }
        }
        Map<String, EventClusterDocument> allClusters = loadClustersMap(clusterLookupIds);

        List<CandidateFeatures> validCandidates = new ArrayList<>();
        int skippedCount = 0;

        for (String eventId : requestedIds) {
            EventDocument event = passedEvents.get(eventId);
            String clusterKey = event != null && event.clusterId() != null && !event.clusterId().isBlank()
                    ? event.clusterId()
                    : eventId;
            EventClusterDocument cluster = allClusters.get(clusterKey);
            if (cluster == null) {
                cluster = allClusters.get(eventId);
            }

            if (cluster != null && !SafetyStatus.isPassed(cluster.safetyStatus())) {
                skippedCount++;
                continue;
            }
            if ((event == null && cluster == null) || isBlocked(event, cluster, rules)) {
                skippedCount++;
                continue;
            }

            validCandidates.add(toCandidateFeatures(eventId, event, cluster));
        }

        if (validCandidates.isEmpty()) {
            throw new PulseHubException(ErrorCode.NO_PASSED_EVENTS, "没有可用于关联度分析的合规事件");
        }
        if (validCandidates.size() == 1) {
            return new CohesionCheckResponse(
                    "single",
                    1.0,
                    List.of(),
                    List.of(validCandidates.get(0).id()),
                    skippedCount,
                    null
            );
        }

        ClusterResult result = EventCohesionScorer.cluster(validCandidates);
        String cohesionLevel;
        String warning;
        if (result.allConnected() && result.avgAllPairSimilarity() >= HIGH_COHESION_THRESHOLD) {
            cohesionLevel = "high";
            warning = null;
        } else if (!result.groups().isEmpty()) {
            cohesionLevel = "partial";
            warning = WARNING_PARTIAL;
        } else {
            cohesionLevel = "low";
            warning = WARNING_LOW;
        }

        List<CohesionGroupSummary> groups = result.groups().stream()
                .map(g -> new CohesionGroupSummary(
                        g.groupId(),
                        g.suggestedLabel(),
                        g.sharedKeywords(),
                        g.memberIds(),
                        g.avgSimilarity()
                ))
                .toList();

        return new CohesionCheckResponse(
                cohesionLevel,
                result.avgAllPairSimilarity(),
                groups,
                result.outlierIds(),
                skippedCount,
                warning
        );
    }

    public LibraryGroupsResponse listLibraryGroups(String userId, String folder) {
        List<SavedEventDocument> savedDocs = savedEventRepository.findByUserIdOrderByPinnedDescUpdatedAtDesc(userId);
        if (savedDocs == null || savedDocs.isEmpty()) {
            return emptyLibraryGroups();
        }

        String folderFilter = blankToNull(folder);
        List<SavedEventDocument> filteredDocs = savedDocs.stream()
                .filter(doc -> folderFilter == null
                        || folderFilter.equals(nonBlankOrDefault(doc.folder(), SavedEventDocument.DEFAULT_FOLDER)))
                .toList();
        if (filteredDocs.isEmpty()) {
            return emptyLibraryGroups();
        }

        Set<String> eventIds = filteredDocs.stream()
                .map(SavedEventDocument::eventId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, EventDocument> passedEvents = loadPassedEventsMap(eventIds);
        Set<String> clusterIds = new LinkedHashSet<>(eventIds);
        for (SavedEventDocument doc : filteredDocs) {
            if (doc.clusterId() != null && !doc.clusterId().isBlank()) {
                clusterIds.add(doc.clusterId());
            }
        }
        for (EventDocument ev : passedEvents.values()) {
            if (ev.clusterId() != null && !ev.clusterId().isBlank()) {
                clusterIds.add(ev.clusterId());
            }
        }
        Map<String, EventClusterDocument> allClusters = loadClustersMap(clusterIds);
        DynamicRulesSnapshot rules = dynamicRules();

        Map<String, LibraryGroupItem> itemByEventId = new LinkedHashMap<>();
        List<CandidateFeatures> candidates = new ArrayList<>();

        for (SavedEventDocument doc : filteredDocs) {
            if (doc.eventId() == null || doc.eventId().isBlank() || itemByEventId.containsKey(doc.eventId())) {
                continue;
            }
            EventDocument event = passedEvents.get(doc.eventId());
            EventClusterDocument cluster = resolveCluster(doc, event, allClusters);
            if (cluster != null && !SafetyStatus.isPassed(cluster.safetyStatus())) {
                continue;
            }
            if ((event == null && cluster == null) || isBlocked(event, cluster, rules)) {
                continue;
            }

            LibraryGroupItem item = toLibraryGroupItem(doc, event, cluster);
            itemByEventId.put(doc.eventId(), item);
            candidates.add(toCandidateFeatures(doc.eventId(), event, cluster));
        }

        if (candidates.isEmpty()) {
            return emptyLibraryGroups();
        }

        ClusterResult result = EventCohesionScorer.cluster(candidates);
        List<LibraryTopicGroup> groups = new ArrayList<>(result.groups().size());
        int groupedCount = 0;
        for (TopicCluster tc : result.groups()) {
            List<LibraryGroupItem> members = tc.memberIds().stream()
                    .map(itemByEventId::get)
                    .filter(item -> item != null)
                    .toList();
            groupedCount += members.size();
            groups.add(new LibraryTopicGroup(
                    tc.groupId(),
                    tc.suggestedLabel(),
                    tc.sharedKeywords(),
                    tc.avgSimilarity(),
                    members
            ));
        }

        List<LibraryGroupItem> outliers = result.outlierIds().stream()
                .map(itemByEventId::get)
                .filter(item -> item != null)
                .toList();

        LibraryGroupSummary summary = new LibraryGroupSummary(
                candidates.size(),
                groupedCount,
                groups.size(),
                outliers.size()
        );
        return new LibraryGroupsResponse(List.copyOf(groups), List.copyOf(outliers), summary);
    }

    public LibrarySuggestionsResponse suggestForEvent(String userId, String eventId) {
        String trimmedEventId = blankToNull(eventId);
        if (trimmedEventId == null) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

        DynamicRulesSnapshot rules = dynamicRules();
        EventDocument targetEvent = eventRepository.findByEventIdAndSafetyStatus(trimmedEventId, SafetyStatus.PASSED.getValue())
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .orElse(null);
        EventClusterDocument targetCluster = eventClusterRepository.findByClusterId(trimmedEventId).orElse(null);
        if (targetCluster == null && targetEvent != null && targetEvent.clusterId() != null
                && !targetEvent.clusterId().isBlank() && !targetEvent.clusterId().equals(trimmedEventId)) {
            targetCluster = eventClusterRepository.findByClusterId(targetEvent.clusterId()).orElse(null);
        }
        if (targetCluster != null && !SafetyStatus.isPassed(targetCluster.safetyStatus())) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }
        if ((targetEvent == null && targetCluster == null) || isBlocked(targetEvent, targetCluster, rules)) {
            throw new PulseHubException(ErrorCode.EVENT_NOT_FOUND);
        }

        List<String> suggestedTags = EventCohesionScorer.deriveSuggestedTags(
                effectiveEventForTags(targetEvent, targetCluster),
                MAX_SUGGESTED_TAGS
        );
        CandidateFeatures targetFeatures = toCandidateFeatures(trimmedEventId, targetEvent, targetCluster);

        List<SavedEventDocument> savedDocs = savedEventRepository.findByUserIdOrderByPinnedDescUpdatedAtDesc(userId);
        if (savedDocs == null || savedDocs.isEmpty()) {
            return new LibrarySuggestionsResponse(trimmedEventId, null, null, suggestedTags);
        }

        Map<String, List<SavedEventDocument>> byCustomFolder = new LinkedHashMap<>();
        Set<String> candidateEventIds = new LinkedHashSet<>();
        for (SavedEventDocument doc : savedDocs) {
            String folder = nonBlankOrDefault(doc.folder(), SavedEventDocument.DEFAULT_FOLDER);
            if (SavedEventDocument.DEFAULT_FOLDER.equals(folder)) {
                continue;
            }
            if (doc.eventId() == null || doc.eventId().isBlank() || trimmedEventId.equals(doc.eventId())) {
                continue;
            }
            byCustomFolder.computeIfAbsent(folder, ignored -> new ArrayList<>()).add(doc);
            candidateEventIds.add(doc.eventId());
        }

        if (byCustomFolder.isEmpty()) {
            return new LibrarySuggestionsResponse(trimmedEventId, null, null, suggestedTags);
        }

        Map<String, EventDocument> passedEvents = loadPassedEventsMap(candidateEventIds);
        Set<String> clusterIds = new LinkedHashSet<>(candidateEventIds);
        for (List<SavedEventDocument> docs : byCustomFolder.values()) {
            for (SavedEventDocument doc : docs) {
                if (doc.clusterId() != null && !doc.clusterId().isBlank()) {
                    clusterIds.add(doc.clusterId());
                }
            }
        }
        for (EventDocument ev : passedEvents.values()) {
            if (ev.clusterId() != null && !ev.clusterId().isBlank()) {
                clusterIds.add(ev.clusterId());
            }
        }
        Map<String, EventClusterDocument> allClusters = loadClustersMap(clusterIds);

        List<FolderMatch> matches = new ArrayList<>();
        for (Map.Entry<String, List<SavedEventDocument>> entry : byCustomFolder.entrySet()) {
            String folderName = entry.getKey();
            double simSum = 0.0;
            double maxSim = -1.0;
            int validCount = 0;
            int relatedCount = 0;
            String bestReason = null;

            for (SavedEventDocument doc : entry.getValue()) {
                EventDocument ev = passedEvents.get(doc.eventId());
                EventClusterDocument cl = resolveCluster(doc, ev, allClusters);
                if (cl != null && !SafetyStatus.isPassed(cl.safetyStatus())) {
                    continue;
                }
                if ((ev == null && cl == null) || isBlocked(ev, cl, rules)) {
                    continue;
                }
                PairScore pair = EventCohesionScorer.scorePair(
                        targetFeatures,
                        toCandidateFeatures(doc.eventId(), ev, cl)
                );
                simSum += pair.similarity();
                validCount++;
                if (pair.related()) {
                    relatedCount++;
                    if (pair.similarity() > maxSim) {
                        maxSim = pair.similarity();
                        bestReason = pair.reason();
                    }
                }
            }

            if (validCount > 0 && relatedCount > 0) {
                double avgSim = EventCohesionScorer.round3(simSum / validCount);
                matches.add(new FolderMatch(folderName, avgSim, maxSim, relatedCount, bestReason));
            }
        }

        if (matches.isEmpty()) {
            return new LibrarySuggestionsResponse(trimmedEventId, null, null, suggestedTags);
        }

        matches.sort(Comparator
                .comparingDouble(FolderMatch::avgSimilarity).reversed()
                .thenComparing(Comparator.comparingDouble(FolderMatch::maxSimilarity).reversed())
                .thenComparing(FolderMatch::folder));

        FolderMatch best = matches.get(0);
        String reason = best.bestReason() != null
                ? "与该分组内 " + best.relatedCount() + " 条收藏相关（" + best.bestReason() + "）"
                : "与该分组内 " + best.relatedCount() + " 条收藏高度相关";
        return new LibrarySuggestionsResponse(trimmedEventId, best.folder(), reason, suggestedTags);
    }

    private Map<String, EventDocument> loadPassedEventsMap(Set<String> eventIds) {
        if (eventIds.isEmpty()) {
            return Map.of();
        }
        List<EventDocument> docs = eventRepository.findByEventIdInAndSafetyStatus(eventIds, SafetyStatus.PASSED.getValue());
        if (docs == null || docs.isEmpty()) {
            return Map.of();
        }
        return docs.stream()
                .filter(e -> SafetyStatus.isPassed(e.safetyStatus()))
                .collect(Collectors.toMap(EventDocument::eventId, Function.identity(), (a, b) -> a));
    }

    private Map<String, EventClusterDocument> loadClustersMap(Set<String> clusterIds) {
        if (clusterIds.isEmpty() || eventClusterRepository == null) {
            return Map.of();
        }
        List<EventClusterDocument> docs = eventClusterRepository.findByClusterIdIn(clusterIds);
        if (docs == null || docs.isEmpty()) {
            return Map.of();
        }
        return docs.stream()
                .collect(Collectors.toMap(EventClusterDocument::clusterId, Function.identity(), (a, b) -> a));
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private static EventClusterDocument resolveCluster(
            SavedEventDocument doc,
            EventDocument event,
            Map<String, EventClusterDocument> allClusters
    ) {
        if (event != null && event.clusterId() != null && !event.clusterId().isBlank()) {
            EventClusterDocument byEventCluster = allClusters.get(event.clusterId());
            if (byEventCluster != null) {
                return byEventCluster;
            }
        }
        if (doc.clusterId() != null && !doc.clusterId().isBlank()) {
            EventClusterDocument bySavedCluster = allClusters.get(doc.clusterId());
            if (bySavedCluster != null) {
                return bySavedCluster;
            }
        }
        return allClusters.get(doc.eventId());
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

    private static CandidateFeatures toCandidateFeatures(
            String id,
            EventDocument event,
            EventClusterDocument cluster
    ) {
        String title = event != null && event.title() != null && !event.title().isBlank()
                ? event.title()
                : (cluster != null && cluster.representativeTitle() != null ? cluster.representativeTitle() : "");
        String summaryLead = event != null ? event.summaryLead() : null;
        String channelKey = event != null && event.channelKey() != null && !event.channelKey().isBlank()
                ? event.channelKey()
                : (cluster != null ? cluster.channelKey() : null);
        List<Double> vector = cluster != null ? cluster.centroidVector() : List.of();
        return EventCohesionScorer.featuresOf(new CandidateInput(
                id,
                channelKey,
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(title),
                summaryLead != null ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(summaryLead) : null,
                vector,
                event
        ));
    }

    private static LibraryGroupItem toLibraryGroupItem(
            SavedEventDocument doc,
            EventDocument event,
            EventClusterDocument cluster
    ) {
        String eventId = event != null ? event.eventId() : cluster.clusterId();
        String clusterId = event != null ? event.clusterId() : cluster.clusterId();
        String title = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                event != null && event.title() != null && !event.title().isBlank()
                        ? event.title()
                        : cluster.representativeTitle()
        );
        String summaryLead = event != null && event.summaryLead() != null
                ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.summaryLead())
                : null;
        String channelKey = event != null ? event.channelKey() : cluster.channelKey();
        int sourceCount = event != null && event.distinctSources() > 0
                ? event.distinctSources()
                : (cluster != null ? cluster.distinctSources() : 0);
        double heatScore = event != null && event.heatScore() > 0
                ? event.heatScore()
                : (cluster != null ? cluster.heatScore() : 0.0);
        Instant updatedAt = event != null && event.updatedAt() != null
                ? event.updatedAt()
                : (cluster != null && cluster.updatedAt() != null ? cluster.updatedAt() : doc.updatedAt());
        List<String> suggestedTags = EventCohesionScorer.deriveSuggestedTags(
                effectiveEventForTags(event, cluster),
                MAX_SUGGESTED_TAGS
        );
        return new LibraryGroupItem(
                doc.savedId(),
                eventId,
                clusterId,
                title,
                summaryLead,
                channelKey,
                nonBlankOrDefault(doc.folder(), SavedEventDocument.DEFAULT_FOLDER),
                doc.tags() != null ? doc.tags() : List.of(),
                suggestedTags,
                sourceCount,
                heatScore,
                updatedAt
        );
    }

    private static EventDocument effectiveEventForTags(EventDocument event, EventClusterDocument cluster) {
        if (event != null && event.title() != null && !event.title().isBlank()) {
            return event;
        }
        String fallbackTitle = cluster != null && cluster.representativeTitle() != null
                ? cluster.representativeTitle()
                : "";
        return new EventDocument(
                null, "tmp", "tmp", "", fallbackTitle, null, null,
                List.of(), List.of(), List.of(), List.of(), List.of(),
                0, 0, "passed", false, 0.0, null, null, EventDocument.CURRENT_SCHEMA_VERSION
        );
    }

    private static List<String> normalizeEventIds(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Set<String> cleaned = new LinkedHashSet<>();
        for (String id : raw) {
            if (id != null && !id.isBlank()) {
                cleaned.add(id.trim());
            }
        }
        return List.copyOf(cleaned);
    }

    private static LibraryGroupsResponse emptyLibraryGroups() {
        return new LibraryGroupsResponse(
                List.of(),
                List.of(),
                new LibraryGroupSummary(0, 0, 0, 0)
        );
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static String nonBlankOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private record FolderMatch(
            String folder,
            double avgSimilarity,
            double maxSimilarity,
            int relatedCount,
            String bestReason
    ) {
    }
}
