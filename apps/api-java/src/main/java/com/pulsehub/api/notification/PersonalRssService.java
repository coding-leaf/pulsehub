package com.pulsehub.api.notification;

import com.pulsehub.api.common.BuiltInSensitiveWordGuard;
import com.pulsehub.api.common.BuiltInSensitiveWordGuard.DynamicRulesSnapshot;
import com.pulsehub.api.common.EditorialTextUtils;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.config.PulseHubProperties;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.domain.EventDocument;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.domain.UserDocument;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.UserRepository;
import com.pulsehub.api.service.ComplianceLexiconService;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Generates personal RSS 2.0 XML feeds authenticated by high-entropy {@code rss_token}.
 * Enforces {@code safety_status == "passed"} and strict XML character escaping.
 */
@Service
public class PersonalRssService {

    private static final int MAX_FEED_ITEMS = 30;
    private static final DateTimeFormatter RFC_1123 = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC);

    private final UserRepository userRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final PulseHubProperties properties;
    private final ComplianceLexiconService complianceLexiconService;

    @Autowired
    public PersonalRssService(
            UserRepository userRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            PulseHubProperties properties,
            ObjectProvider<ComplianceLexiconService> complianceLexiconServiceProvider
    ) {
        this(
                userRepository,
                deliveryLogRepository,
                eventRepository,
                properties,
                complianceLexiconServiceProvider != null ? complianceLexiconServiceProvider.getIfAvailable() : null
        );
    }

    public PersonalRssService(
            UserRepository userRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            PulseHubProperties properties
    ) {
        this(userRepository, deliveryLogRepository, eventRepository, properties, (ComplianceLexiconService) null);
    }

    public PersonalRssService(
            UserRepository userRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            PulseHubProperties properties,
            ComplianceLexiconService complianceLexiconService
    ) {
        this.userRepository = userRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.properties = properties;
        this.complianceLexiconService = complianceLexiconService;
    }

    public String renderPersonalRss(String rssToken) {
        if (rssToken == null || rssToken.isBlank()) {
            throw new PulseHubException(ErrorCode.NOT_FOUND, "rss feed not found");
        }
        UserDocument user = userRepository.findByRssToken(rssToken.trim())
                .filter(u -> "active".equals(u.status()))
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "rss feed not found"));

        List<DeliveryLogDocument> recentDeliveries = deliveryLogRepository.findByUserIdAndStatusOrderByCreatedAtDesc(
                user.userId(),
                "sent",
                PageRequest.of(0, 80)
        );

        Map<String, DeliveryLogDocument> uniqueByEvent = new LinkedHashMap<>();
        for (DeliveryLogDocument delivery : recentDeliveries) {
            if (delivery.eventId() != null && !delivery.eventId().isBlank()) {
                uniqueByEvent.putIfAbsent(delivery.eventId(), delivery);
                if (uniqueByEvent.size() >= MAX_FEED_ITEMS) {
                    break;
                }
            }
        }

        List<EventDocument> passedEvents = uniqueByEvent.isEmpty()
                ? List.of()
                : eventRepository.findByEventIdInAndSafetyStatus(
                        uniqueByEvent.keySet(),
                        SafetyStatus.PASSED.getValue()
                );

        Map<String, EventDocument> passedMap = new LinkedHashMap<>();
        for (EventDocument event : passedEvents) {
            if (SafetyStatus.isPassed(event.safetyStatus())) {
                passedMap.put(event.eventId(), event);
            }
        }

        DynamicRulesSnapshot rules = complianceLexiconService != null
                ? complianceLexiconService.getDynamicRulesSnapshot()
                : DynamicRulesSnapshot.EMPTY;
        String webBaseUrl = properties.webBaseUrl();
        String selfUrl = properties.publicBaseUrl() + "/api/v1/rss/" + escapeXml(user.rssToken()) + ".xml";

        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        xml.append("<rss version=\"2.0\">\n");
        xml.append("  <channel>\n");
        xml.append("    <title>").append(escapeXml("PulseHub 个人主题雷达 - " + safeDisplayName(user, rules))).append("</title>\n");
        xml.append("    <link>").append(escapeXml(webBaseUrl)).append("</link>\n");
        xml.append("    <description>").append(escapeXml("PulseHub 脉络智汇个人主题雷达精选事件与多源客观综述")).append("</description>\n");
        xml.append("    <language>zh-cn</language>\n");
        xml.append("    <lastBuildDate>").append(RFC_1123.format(Instant.now())).append("</lastBuildDate>\n");
        xml.append("    <docs>").append(escapeXml(selfUrl)).append("</docs>\n");

        for (Map.Entry<String, DeliveryLogDocument> entry : uniqueByEvent.entrySet()) {
            EventDocument event = passedMap.get(entry.getKey());
            if (event == null || BuiltInSensitiveWordGuard.hasAnyHardBlockSignal(rules, event.title(), event.summaryLead())) {
                continue;
            }
            DeliveryLogDocument delivery = entry.getValue();
            String eventLink = webBaseUrl + "/events/" + event.eventId();
            Instant pubDate = event.publishedAt() != null
                    ? event.publishedAt()
                    : (delivery.createdAt() != null ? delivery.createdAt() : Instant.now());

            String cleanedSummary = BuiltInSensitiveWordGuard.sanitizeLeaderNames(
                    EditorialTextUtils.stripInlineCitations(event.summaryLead())
            );
            String summary = !cleanedSummary.isBlank()
                    ? cleanedSummary
                    : "点击查看该事件的多源报道与时间线进展。";
            String safeTitle = BuiltInSensitiveWordGuard.sanitizeLeaderNames(event.title());
            String safeRadarName = safeRadarName(delivery.radarName(), rules);
            String description = "[" + safeRadarName + "] " + summary;

            xml.append("    <item>\n");
            xml.append("      <title>").append(escapeXml(safeTitle)).append("</title>\n");
            xml.append("      <link>").append(escapeXml(eventLink)).append("</link>\n");
            xml.append("      <guid isPermaLink=\"false\">").append(escapeXml(event.eventId())).append("</guid>\n");
            xml.append("      <category>").append(escapeXml(EditorialTextUtils.channelDisplayName(event.channelKey()))).append("</category>\n");
            xml.append("      <pubDate>").append(RFC_1123.format(pubDate)).append("</pubDate>\n");
            xml.append("      <description>").append(escapeXml(description)).append("</description>\n");
            xml.append("    </item>\n");
        }

        xml.append("  </channel>\n");
        xml.append("</rss>\n");
        return xml.toString();
    }

    private static String safeDisplayName(UserDocument user, DynamicRulesSnapshot rules) {
        String raw = user.displayName();
        if (raw == null || raw.isBlank() || BuiltInSensitiveWordGuard.hasHardBlockSignal(raw, rules)) {
            return "订阅源";
        }
        return BuiltInSensitiveWordGuard.sanitizeLeaderNames(raw);
    }

    private static String safeRadarName(String raw, DynamicRulesSnapshot rules) {
        if (raw == null || raw.isBlank() || BuiltInSensitiveWordGuard.hasHardBlockSignal(raw, rules)) {
            return "主题雷达";
        }
        return BuiltInSensitiveWordGuard.sanitizeLeaderNames(raw);
    }

    public static String escapeXml(String input) {
        if (input == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            // Strip illegal XML 1.0 control characters
            if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                continue;
            }
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
