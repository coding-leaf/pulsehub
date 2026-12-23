package com.pulsehub.api.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventClusterDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.IntelReportDocument;
import com.pulsehub.api.domain.NotificationChannelDocument;
import com.pulsehub.api.domain.QuotaUsageDocument;
import com.pulsehub.api.domain.RadarRuleDocument;
import com.pulsehub.api.domain.ReportTemplateDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.messaging.RedisStreamPublisher;
import com.pulsehub.api.messaging.StreamEnvelope;
import com.pulsehub.api.messaging.StreamTopics;
import com.pulsehub.api.notification.ExternalNotificationDispatcher;
import com.pulsehub.api.quota.QuotaMetric;
import com.pulsehub.api.quota.QuotaService;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.IntelReportRepository;
import com.pulsehub.api.repository.NotificationChannelRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.ReportTemplateRepository;
import com.pulsehub.api.repository.UserRepository;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Periodically enqueues scheduled radar AI reports (weekly Monday / daily, Asia/Shanghai)
 * with atomic CAS claiming, zero-event silent skip, quota gating, and optional external summary delivery.
 */
@Service
public class IntelReportScheduleService {

    private static final Logger log = LoggerFactory.getLogger(IntelReportScheduleService.class);
    static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    private static final String CHANNEL_IN_APP = "in_app";
    private static final List<String> EXCLUDED_ALERT_TYPES = List.of(
            "report_ready", "report_failed", "channel_digest"
    );
    private static final int MAX_NOTIFY_BATCH = 20;
    private static final int SUMMARY_PREVIEW_LIMIT = 240;
    private static final int TAKEAWAY_PREVIEW_LIMIT = 120;

    private final MongoTemplate mongoTemplate;
    private final IntelReportRepository reportRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final ReportTemplateRepository reportTemplateRepository;
    private final EventRepository eventRepository;
    private final EventClusterRepository eventClusterRepository;
    private final UserRepository userRepository;
    private final NotificationChannelRepository notificationChannelRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EffectivePlanService effectivePlanService;
    private final QuotaService quotaService;
    private final RedisStreamPublisher streamPublisher;
    private final ObjectMapper objectMapper;
    private final ExternalNotificationDispatcher dispatcher;
    private final PulseHubProperties properties;
    private final ComplianceLexiconService complianceLexiconService;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    @Autowired
    public IntelReportScheduleService(
            MongoTemplate mongoTemplate,
            IntelReportRepository reportRepository,
            RadarRuleRepository radarRuleRepository,
            ObjectProvider<ReportTemplateRepository> reportTemplateRepositoryProvider,
            EventRepository eventRepository,
            ObjectProvider<EventClusterRepository> eventClusterRepositoryProvider,
            UserRepository userRepository,
            NotificationChannelRepository notificationChannelRepository,
            DeliveryLogRepository deliveryLogRepository,
            ObjectProvider<EffectivePlanService> effectivePlanServiceProvider,
            QuotaService quotaService,
            RedisStreamPublisher streamPublisher,
            ObjectMapper objectMapper,
            ExternalNotificationDispatcher dispatcher,
            PulseHubProperties properties,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                mongoTemplate,
                reportRepository,
                radarRuleRepository,
                reportTemplateRepositoryProvider != null ? reportTemplateRepositoryProvider.getIfAvailable() : null,
                eventRepository,
                eventClusterRepositoryProvider != null ? eventClusterRepositoryProvider.getIfAvailable() : null,
                userRepository,
                notificationChannelRepository,
                deliveryLogRepository,
                effectivePlanServiceProvider != null ? effectivePlanServiceProvider.getIfAvailable() : null,
                quotaService,
                streamPublisher,
                objectMapper,
                dispatcher,
                properties,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null,
                Clock.system(SHANGHAI_ZONE)
        );
    }

    public IntelReportScheduleService(
            MongoTemplate mongoTemplate,
            IntelReportRepository reportRepository,
            RadarRuleRepository radarRuleRepository,
            ReportTemplateRepository reportTemplateRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository,
            UserRepository userRepository,
            NotificationChannelRepository notificationChannelRepository,
            DeliveryLogRepository deliveryLogRepository,
            EffectivePlanService effectivePlanService,
            QuotaService quotaService,
            RedisStreamPublisher streamPublisher,
            ObjectMapper objectMapper,
            ExternalNotificationDispatcher dispatcher,
            PulseHubProperties properties,
            ComplianceLexiconService complianceLexiconService,
            Clock clock
    ) {
        this.mongoTemplate = mongoTemplate;
        this.reportRepository = reportRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.reportTemplateRepository = reportTemplateRepository;
        this.eventRepository = eventRepository;
        this.eventClusterRepository = eventClusterRepository;
        this.userRepository = userRepository;
        this.notificationChannelRepository = notificationChannelRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.effectivePlanService = effectivePlanService;
        this.quotaService = quotaService;
        this.streamPublisher = streamPublisher;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.dispatcher = dispatcher;
        this.properties = properties;
        this.complianceLexiconService = complianceLexiconService;
        this.clock = clock != null ? clock : Clock.system(SHANGHAI_ZONE);
    }

    @Scheduled(fixedDelayString = "${pulsehub.report-schedule.poll-delay-ms:60000}")
    public void pollAndEnqueueDueScheduledReports() {
        ZonedDateTime nowShanghai = ZonedDateTime.now(clock.withZone(SHANGHAI_ZONE));
        LocalDate todayDate = nowShanghai.toLocalDate();
        String today = todayDate.toString();
        String nowTime = nowShanghai.toLocalTime().format(TIME_FORMATTER);
        Instant nowInstant = nowShanghai.toInstant();

        List<RadarRuleDocument> scheduledRadars = mongoTemplate.find(
                Query.query(Criteria.where("enabled").is(true)
                        .and("report_schedule_enabled").is(true)),
                RadarRuleDocument.class
        );
        if (scheduledRadars == null || scheduledRadars.isEmpty()) {
            return;
        }

        DynamicRulesSnapshot rules = dynamicRules();
        for (RadarRuleDocument radar : scheduledRadars) {
            try {
                processSingleScheduledRadar(radar, todayDate, today, nowTime, nowInstant, rules);
            } catch (Exception ex) {
                log.warn("Scheduled AI report processing failed radar_id={} error={}",
                        radar.radarId(), ex.getMessage());
            }
        }
    }

    @Scheduled(fixedDelayString = "${pulsehub.report-schedule.notify-poll-delay-ms:30000}")
    public void pollAndDeliverCompletedScheduledReports() {
        Instant now = Instant.now(clock);
        Query query = Query.query(Criteria.where("status").is(IntelReportDocument.STATUS_COMPLETED)
                        .and("notify_external_on_complete").is(true)
                        .and("external_notified_at").is(null))
                .with(Sort.by(Sort.Order.asc("updated_at")))
                .limit(MAX_NOTIFY_BATCH);
        List<IntelReportDocument> pendingReports = mongoTemplate.find(query, IntelReportDocument.class);
        if (pendingReports == null || pendingReports.isEmpty()) {
            return;
        }

        DynamicRulesSnapshot rules = dynamicRules();
        for (IntelReportDocument report : pendingReports) {
            try {
                deliverCompletedReportIfClaimed(report, now, rules);
            } catch (Exception ex) {
                log.warn("Scheduled AI report external notification failed report_id={} error={}",
                        report.reportId(), ex.getMessage());
            }
        }
    }

    private void processSingleScheduledRadar(
            RadarRuleDocument radar,
            LocalDate todayDate,
            String today,
            String nowTime,
            Instant nowInstant,
            DynamicRulesSnapshot rules
    ) {
        String frequency = radar.effectiveReportScheduleFrequency();
        if (RadarRuleDocument.REPORT_FREQ_WEEKLY_MONDAY.equals(frequency)
                && todayDate.getDayOfWeek() != DayOfWeek.MONDAY) {
            return;
        }
        String scheduleTime = radar.effectiveReportScheduleTime();
        if (nowTime.compareTo(scheduleTime) < 0 || today.equals(radar.lastScheduledReportDay())) {
            return;
        }

        Query claimQuery = Query.query(Criteria.where("radar_id").is(radar.radarId())
                .and("enabled").is(true)
                .and("report_schedule_enabled").is(true)
                .and("last_scheduled_report_day").ne(today));
        Update claimUpdate = new Update()
                .set("last_scheduled_report_day", today)
                .set("updated_at", nowInstant);

        RadarRuleDocument claimed = mongoTemplate.findAndModify(
                claimQuery,
                claimUpdate,
                FindAndModifyOptions.options().returnNew(true),
                RadarRuleDocument.class
        );
        if (claimed == null) {
            return;
        }

        // Resolve passed events inside the lookback window (weekly_monday=7d, daily=24h).
        Duration lookback = RadarRuleDocument.REPORT_FREQ_DAILY.equals(frequency)
                ? Duration.ofHours(24)
                : Duration.ofDays(7);
        Instant windowStart = nowInstant.minus(lookback);
        List<String> passedEventIds = resolvePassedWindowEvents(claimed.userId(), claimed.radarId(), windowStart, rules);
        if (passedEventIds.isEmpty()) {
            // 0 passed events: silent skip — 0 quota, 0 AI tokens.
            log.info("Skipping scheduled AI report with zero new passed events radar_id={} window_start={}",
                    claimed.radarId(), windowStart);
            return;
        }

        Optional<UserDocument> ownerOpt = userRepository.findByUserId(claimed.userId());
        if (ownerOpt.isEmpty() || !"active".equalsIgnoreCase(ownerOpt.get().status())) {
            log.info("Skipping scheduled AI report for inactive or missing user radar_id={} user_id={}",
                    claimed.radarId(), claimed.userId());
            return;
        }
        UserDocument owner = ownerOpt.get();
        String planTier = resolvePlanTier(owner.userId(), owner.planTier());

        String quotaDay = null;
        if (quotaService != null) {
            try {
                QuotaUsageDocument consumed = quotaService.consume(
                        owner.userId(), planTier, QuotaMetric.RADAR_DIGESTS);
                quotaDay = consumed != null ? consumed.day() : null;
            } catch (PulseHubException ex) {
                if (ex.getErrorCode() == ErrorCode.QUOTA_EXCEEDED) {
                    log.info("Skipping scheduled AI report due to quota exceeded radar_id={} user_id={}",
                            claimed.radarId(), owner.userId());
                    return;
                }
                throw ex;
            }
        }

        ResolvedTemplate template = resolveTemplateWithFallback(claimed, rules);
        String writingStyle = normalizeScheduleWritingStyle(claimed.reportScheduleWritingStyle());
        String lengthTier = normalizeScheduleLengthTier(claimed.effectiveReportScheduleLengthTier());
        String customStyleNote = resolveScheduleCustomStyleNote(claimed, rules);
        String workspaceId = (claimed.workspaceId() != null && !claimed.workspaceId().isBlank())
                ? claimed.workspaceId()
                : ((owner.workspaceId() != null && !owner.workspaceId().isBlank()) ? owner.workspaceId() : owner.userId());
        String reportId = "rpt_" + randomHex(6);
        String generationId = IntelReportService.newGenerationId();
        String placeholderTitle = IntelReportService.buildPlaceholderTitle(
                claimed.name(), template.templateType(), template.templateName());

        IntelReportDocument doc = new IntelReportDocument(
                null,
                reportId,
                owner.userId(),
                workspaceId,
                placeholderTitle,
                template.templateType(),
                "radar",
                claimed.radarId(),
                List.copyOf(passedEventIds),
                template.defaultFocusNote(),
                "",
                List.of(),
                List.of(),
                List.of(),
                null,
                "",
                0,
                0,
                0,
                0.0,
                0.0,
                nowInstant,
                nowInstant,
                IntelReportDocument.CURRENT_SCHEMA_VERSION,
                IntelReportDocument.STATUS_QUEUED,
                null,
                null,
                claimed.name(),
                quotaDay,
                false,
                template.customTemplateId(),
                template.templateName(),
                template.customSections(),
                template.customTone(),
                IntelReportDocument.TRIGGER_SCHEDULED,
                Boolean.TRUE.equals(claimed.reportScheduleNotifyExternal()),
                null,
                generationId,
                null,
                writingStyle,
                lengthTier,
                customStyleNote
        );
        IntelReportDocument saved = reportRepository.save(doc);
        publishOrRollback(saved, owner.userId(), quotaDay, nowInstant);
    }

    private void deliverCompletedReportIfClaimed(
            IntelReportDocument report,
            Instant now,
            DynamicRulesSnapshot rules
    ) {
        Query claimQuery = Query.query(Criteria.where("report_id").is(report.reportId())
                .and("status").is(IntelReportDocument.STATUS_COMPLETED)
                .and("notify_external_on_complete").is(true)
                .and("external_notified_at").is(null));
        Update claimUpdate = new Update()
                .set("external_notified_at", now)
                .set("updated_at", now);

        IntelReportDocument claimed = mongoTemplate.findAndModify(
                claimQuery,
                claimUpdate,
                FindAndModifyOptions.options().returnNew(true),
                IntelReportDocument.class
        );
        if (claimed == null) {
            return;
        }

        // Fail-Closed verification before external push:
        // 1) All source events must still exist and remain safety_status == "passed".
        // 2) Report content pushed externally must pass sensitive word guard & investment advice check.
        List<String> sourceEventIds = claimed.sourceEventIds();
        if (sourceEventIds == null || sourceEventIds.isEmpty()) {
            log.warn("Blocked external notification for completed scheduled report without source events report_id={}",
                    claimed.reportId());
            return;
        }
        Set<String> blockedOrMissing = IntelReportService.findBlockedOrMissingEventIds(
                sourceEventIds, rules, eventRepository, eventClusterRepository);
        if (!blockedOrMissing.isEmpty()) {
            log.warn("Blocked external notification for completed scheduled report due to non-passed source events report_id={} blocked_count={}",
                    claimed.reportId(), blockedOrMissing.size());
            return;
        }
        if (hasUnsafeExternalReportContent(claimed, rules)) {
            log.warn("Blocked external notification for completed scheduled report due to safety guard report_id={}",
                    claimed.reportId());
            return;
        }

        List<String> scopedChannelIds = List.of();
        if (claimed.sourceRadarId() != null && !claimed.sourceRadarId().isBlank() && radarRuleRepository != null) {
            Optional<RadarRuleDocument> radarOpt = radarRuleRepository.findByRadarIdAndUserId(
                    claimed.sourceRadarId(), claimed.userId());
            if (radarOpt.isPresent() && radarOpt.get().notificationChannelIds() != null) {
                scopedChannelIds = radarOpt.get().notificationChannelIds();
            }
        }
        boolean restrictChannels = !scopedChannelIds.isEmpty();
        Set<String> allowedIds = new HashSet<>(scopedChannelIds);

        List<NotificationChannelDocument> externalChannels = notificationChannelRepository
                .findByUserIdAndEnabledTrueOrderByCreatedAtAsc(claimed.userId())
                .stream()
                .filter(c -> !CHANNEL_IN_APP.equals(c.channelType()))
                .filter(c -> !restrictChannels || allowedIds.contains(c.channelConfigId()))
                .toList();
        if (externalChannels.isEmpty()) {
            return;
        }

        String planTier = userRepository.findByUserId(claimed.userId())
                .map(u -> resolvePlanTier(u.userId(), u.planTier()))
                .orElse(EffectivePlanService.PLAN_FREE);

        String safeTitle = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                EditorialTextUtils.stripInlineCitations(claimed.title()));
        String templateLabel = EditorialTextUtils.reportTemplateDisplayName(
                claimed.templateType(), claimed.templateName());
        String safeSummary = EditorialTextUtils.smartTruncate(
                BuiltInSensitiveWordGuard.sanitizeLeaderNames(claimed.executiveSummary()),
                SUMMARY_PREVIEW_LIMIT
        );
        String topTakeaway = resolveTopTakeawayPreview(claimed.keyTakeaways(), safeSummary);
        String reportUrl = properties.webBaseUrl() + "/reports?reportId=" + claimed.reportId();
        String subject = "【PulseHub 定时" + templateLabel + "】" + safeTitle;
        String messageText = buildExternalMessage(
                safeTitle, templateLabel, claimed.radarName(), safeSummary, topTakeaway, reportUrl);

        for (NotificationChannelDocument channel : externalChannels) {
            String idempotencyKey = "report_ext:" + claimed.reportId() + ":" + channel.channelConfigId();
            if (deliveryLogRepository.existsByIdempotencyKey(idempotencyKey)) {
                continue;
            }
            try {
                if (quotaService != null) {
                    quotaService.consume(claimed.userId(), planTier, QuotaMetric.WEBHOOK_PUSHES);
                }
            } catch (PulseHubException ex) {
                if (ex.getErrorCode() == ErrorCode.QUOTA_EXCEEDED) {
                    saveDeliveryLog(idempotencyKey, claimed, safeTitle, safeSummary, channel,
                            "skipped", 0, "webhook_pushes quota exceeded", null, now);
                    continue;
                }
                throw ex;
            }

            ExternalNotificationDispatcher.DispatchResult result = dispatcher.dispatch(
                    channel,
                    subject,
                    messageText,
                    "encrypted target decrypt failed",
                    "missing encrypted target"
            );
            saveDeliveryLog(
                    idempotencyKey,
                    claimed,
                    safeTitle,
                    safeSummary,
                    channel,
                    result.delivered() ? "sent" : "failed",
                    1,
                    result.errorMessage(),
                    result.delivered() ? now : null,
                    now
            );
        }
    }

    private List<String> resolvePassedWindowEvents(
            String userId,
            String radarId,
            Instant windowStart,
            DynamicRulesSnapshot rules
    ) {
        Query logQuery = Query.query(Criteria.where("user_id").is(userId)
                        .and("radar_id").is(radarId)
                        .and("channel_type").is(CHANNEL_IN_APP)
                        .and("alert_type").nin(EXCLUDED_ALERT_TYPES)
                        .and("created_at").gte(windowStart))
                .with(Sort.by(Sort.Order.desc("created_at")))
                .limit(IntelReportService.MAX_REPORT_EVENTS * 3);
        logQuery.fields().include("event_id");

        List<Document> logDocs = mongoTemplate.find(logQuery, Document.class, "delivery_logs");
        if (logDocs == null || logDocs.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> candidateIds = new LinkedHashSet<>();
        for (Document doc : logDocs) {
            String eventId = doc.getString("event_id");
            if (eventId != null && !eventId.isBlank()) {
                candidateIds.add(eventId.trim());
            }
        }
        if (candidateIds.isEmpty()) {
            return List.of();
        }

        List<EventDocument> passedEvents = eventRepository.findByEventIdInAndSafetyStatus(
                candidateIds, SafetyStatus.PASSED.getValue());
        if (passedEvents == null || passedEvents.isEmpty()) {
            return List.of();
        }

        Map<String, EventDocument> safeByEventId = new HashMap<>();
        Set<String> clusterIds = new HashSet<>();
        for (EventDocument event : passedEvents) {
            if (event == null || event.eventId() == null) {
                continue;
            }
            if (!SafetyStatus.isPassed(event.safetyStatus())
                    || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
                continue;
            }
            safeByEventId.put(event.eventId(), event);
            if (event.clusterId() != null && !event.clusterId().isBlank()) {
                clusterIds.add(event.clusterId());
            }
        }

        Set<String> blockedClusterIds = new HashSet<>();
        if (!clusterIds.isEmpty() && eventClusterRepository != null) {
            List<EventClusterDocument> clusters = eventClusterRepository.findByClusterIdIn(clusterIds);
            if (clusters != null) {
                for (EventClusterDocument cluster : clusters) {
                    if (cluster != null && cluster.clusterId() != null
                            && (!SafetyStatus.isPassed(cluster.safetyStatus())
                                    || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                                            rules, cluster.representativeTitle()))) {
                        blockedClusterIds.add(cluster.clusterId());
                    }
                }
            }
        }

        return candidateIds.stream()
                .filter(id -> {
                    EventDocument event = safeByEventId.get(id);
                    if (event == null) {
                        return false;
                    }
                    return event.clusterId() == null || !blockedClusterIds.contains(event.clusterId());
                })
                .limit(IntelReportService.MAX_REPORT_EVENTS)
                .toList();
    }

    private static String normalizeScheduleWritingStyle(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(java.util.Locale.ROOT);
        return IntelReportService.VALID_WRITING_STYLES.contains(normalized) ? normalized : null;
    }

    private static String normalizeScheduleLengthTier(String raw) {
        if (raw == null || raw.isBlank()) {
            return IntelReportService.DEFAULT_LENGTH_TIER;
        }
        String normalized = raw.trim().toLowerCase(java.util.Locale.ROOT);
        return IntelReportService.VALID_LENGTH_TIERS.contains(normalized)
                ? normalized
                : IntelReportService.DEFAULT_LENGTH_TIER;
    }

    private String resolveScheduleCustomStyleNote(RadarRuleDocument radar, DynamicRulesSnapshot rules) {
        String raw = radar.reportScheduleCustomStyleNote();
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > IntelReportService.MAX_CUSTOM_STYLE_NOTE_LENGTH) {
            log.warn("Scheduled report custom_style_note exceeded max length, degrading to null radar_id={}",
                    radar.radarId());
            return null;
        }
        try {
            ReportTemplateService.assertFieldAllowed(trimmed, "定时研报自定义写作风格", rules);
        } catch (PulseHubException ex) {
            log.warn("Scheduled report custom_style_note failed safety check, degrading to null radar_id={}",
                    radar.radarId());
            return null;
        }
        return trimmed;
    }

    private ResolvedTemplate resolveTemplateWithFallback(RadarRuleDocument radar, DynamicRulesSnapshot rules) {
        String templateType = radar.effectiveReportScheduleTemplateType();
        if (!IntelReportService.TEMPLATE_CUSTOM.equals(templateType)) {
            String safeType = IntelReportService.VALID_TEMPLATES.contains(templateType)
                    ? templateType
                    : RadarRuleDocument.DEFAULT_REPORT_TEMPLATE_TYPE;
            return new ResolvedTemplate(safeType, null, null, List.of(), null, null);
        }
        String customTemplateId = radar.reportScheduleCustomTemplateId();
        if (customTemplateId == null || customTemplateId.isBlank() || reportTemplateRepository == null) {
            return new ResolvedTemplate(
                    RadarRuleDocument.DEFAULT_REPORT_TEMPLATE_TYPE, null, null, List.of(), null, null);
        }
        Optional<ReportTemplateDocument> tplOpt = reportTemplateRepository.findByTemplateIdAndUserId(
                customTemplateId.trim(), radar.userId());
        if (tplOpt.isEmpty()) {
            log.info("Custom report template missing, falling back to weekly_brief radar_id={} template_id={}",
                    radar.radarId(), customTemplateId);
            return new ResolvedTemplate(
                    RadarRuleDocument.DEFAULT_REPORT_TEMPLATE_TYPE, null, null, List.of(), null, null);
        }
        ReportTemplateDocument tpl = tplOpt.get();
        if (tpl.sections() == null || tpl.sections().size() < ReportTemplateService.MIN_SECTIONS) {
            return new ResolvedTemplate(
                    RadarRuleDocument.DEFAULT_REPORT_TEMPLATE_TYPE, null, null, List.of(), null, null);
        }
        try {
            ReportTemplateService.validateTemplateSafety(
                    tpl.name(), tpl.description(), tpl.sections(), tpl.toneGuide(), tpl.defaultFocusNote(), rules);
        } catch (PulseHubException ex) {
            log.warn("Custom report template failed safety check, falling back to weekly_brief radar_id={} template_id={}",
                    radar.radarId(), tpl.templateId());
            return new ResolvedTemplate(
                    RadarRuleDocument.DEFAULT_REPORT_TEMPLATE_TYPE, null, null, List.of(), null, null);
        }
        return new ResolvedTemplate(
                IntelReportService.TEMPLATE_CUSTOM,
                tpl.templateId(),
                tpl.name(),
                List.copyOf(tpl.sections()),
                tpl.toneGuide(),
                tpl.defaultFocusNote()
        );
    }

    private void publishOrRollback(IntelReportDocument saved, String userId, String quotaDay, Instant now) {
        try {
            Map<String, Object> payload = IntelReportService.buildReportRequestPayload(saved, userId, quotaDay);
            String payloadJson = objectMapper.writeValueAsString(payload);
            streamPublisher.publish(
                    StreamTopics.REPORT_REQUESTS,
                    StreamEnvelope.aiRequest("report.generate", null, payloadJson)
            );
        } catch (JsonProcessingException | RuntimeException ex) {
            log.warn("Failed to publish scheduled report request report_id={} error={}",
                    saved.reportId(), ex.getMessage());
            try {
                Criteria rollbackCriteria = Criteria.where("report_id").is(saved.reportId())
                        .and("user_id").is(userId);
                if (saved.generationId() != null && !saved.generationId().isBlank()) {
                    rollbackCriteria = rollbackCriteria.and("generation_id").is(saved.generationId());
                }
                mongoTemplate.updateFirst(
                        Query.query(rollbackCriteria),
                        new Update()
                                .set("status", IntelReportDocument.STATUS_FAILED)
                                .set("error_code", ErrorCode.DEPENDENCY_UNAVAILABLE.name())
                                .set("error_message", IntelReportService.QUEUE_UNAVAILABLE_MESSAGE)
                                .set("quota_refunded", true)
                                .set("updated_at", now),
                        IntelReportDocument.class
                );
            } catch (RuntimeException ignored) {
                // Best effort
            }
            if (quotaService != null && quotaDay != null && !quotaDay.isBlank()) {
                try {
                    quotaService.refund(userId, quotaDay, QuotaMetric.RADAR_DIGESTS);
                } catch (RuntimeException ignored) {
                    // Best effort
                }
            }
        }
    }

    private void saveDeliveryLog(
            String idempotencyKey,
            IntelReportDocument report,
            String safeTitle,
            String safeSummary,
            NotificationChannelDocument channel,
            String status,
            int attemptCount,
            String errorMessage,
            Instant sentAt,
            Instant createdAt
    ) {
        try {
            deliveryLogRepository.save(new DeliveryLogDocument(
                    null,
                    "dlv_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16),
                    idempotencyKey,
                    report.userId(),
                    report.sourceRadarId() != null ? report.sourceRadarId() : "",
                    report.radarName() != null ? BuiltInSensitiveWordGuard.sanitizeLeaderNames(report.radarName()) : "定时专题研报",
                    report.reportId(),
                    safeTitle,
                    safeSummary,
                    "",
                    channel.channelType(),
                    channel.channelConfigId(),
                    1.0,
                    List.of(),
                    status,
                    null,
                    attemptCount,
                    errorMessage,
                    sentAt,
                    createdAt,
                    DeliveryLogDocument.CURRENT_SCHEMA_VERSION,
                    "report_ready",
                    null
            ));
        } catch (DuplicateKeyException ignored) {
            // Concurrent duplicate already recorded
        }
    }

    private String resolvePlanTier(String userId, String rawPlanTier) {
        if (effectivePlanService == null) {
            return EffectivePlanService.PLAN_PRO.equalsIgnoreCase(rawPlanTier)
                    ? EffectivePlanService.PLAN_PRO
                    : EffectivePlanService.PLAN_FREE;
        }
        return effectivePlanService.resolvePlanTier(userId, rawPlanTier);
    }

    private DynamicRulesSnapshot dynamicRules() {
        return complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
    }

    private String randomHex(int byteLength) {
        byte[] bytes = new byte[byteLength];
        secureRandom.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static String buildExternalMessage(
            String safeTitle,
            String templateLabel,
            String radarName,
            String safeSummary,
            String topTakeaway,
            String reportUrl
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append("【PulseHub 脉络智汇 · 定时").append(templateLabel).append("已生成】\n");
        sb.append("研报标题：").append(safeTitle).append("\n");
        if (radarName != null && !radarName.isBlank()) {
            sb.append("关联雷达：").append(BuiltInSensitiveWordGuard.sanitizeLeaderNames(radarName.trim())).append("\n");
        }
        if (safeSummary != null && !safeSummary.isBlank()) {
            sb.append("核心摘要：").append(safeSummary).append("\n");
        }
        if (topTakeaway != null && !topTakeaway.isBlank()) {
            sb.append("核心结论：").append(topTakeaway).append("\n");
        }
        sb.append("查看全文：").append(reportUrl);
        return sb.toString();
    }

    private static String resolveTopTakeawayPreview(
            List<IntelReportDocument.ReportBulletPoint> keyTakeaways,
            String safeSummary
    ) {
        if (keyTakeaways == null || keyTakeaways.isEmpty()) {
            return "";
        }
        for (IntelReportDocument.ReportBulletPoint bp : keyTakeaways) {
            if (bp == null || bp.text() == null || bp.text().isBlank()) {
                continue;
            }
            String preview = EditorialTextUtils.smartTruncate(
                    BuiltInSensitiveWordGuard.sanitizeLeaderNames(bp.text()),
                    TAKEAWAY_PREVIEW_LIMIT
            );
            if (!preview.isEmpty() && !preview.equals(safeSummary)) {
                return preview;
            }
        }
        return "";
    }

    private static boolean hasUnsafeExternalReportContent(
            IntelReportDocument report,
            DynamicRulesSnapshot rules
    ) {
        if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(
                rules, report.title(), report.executiveSummary(), report.radarName())) {
            return true;
        }
        if (BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(report.title(), rules)
                || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(report.executiveSummary(), rules)
                || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(report.radarName(), rules)) {
            return true;
        }
        if (report.sections() != null) {
            for (IntelReportDocument.ReportSection section : report.sections()) {
                if (section == null) {
                    continue;
                }
                if (BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, section.heading(), section.content())
                        || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(section.heading(), rules)
                        || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(section.content(), rules)) {
                    return true;
                }
                if (section.bulletPoints() != null) {
                    for (IntelReportDocument.ReportBulletPoint bp : section.bulletPoints()) {
                        if (bp != null && (BuiltInSensitiveWordGuard.hasHardBlockSignal(bp.text(), rules)
                                || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(bp.text(), rules))) {
                            return true;
                        }
                    }
                }
            }
        }
        if (report.keyTakeaways() != null) {
            for (IntelReportDocument.ReportBulletPoint bp : report.keyTakeaways()) {
                if (bp != null && (BuiltInSensitiveWordGuard.hasHardBlockSignal(bp.text(), rules)
                        || BuiltInSensitiveWordGuard.hasInvestmentAdviceSignal(bp.text(), rules))) {
                    return true;
                }
            }
        }
        return false;
    }

    private record ResolvedTemplate(
            String templateType,
            String customTemplateId,
            String templateName,
            List<String> customSections,
            String customTone,
            String defaultFocusNote
    ) {
    }
}
