package com.pulsehub.api.service;

import com.pulsehub.api.domain.RadarRuleDocument;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Periodically polls radars with {@code digest_schedule_enabled=true}, atomically claims due
 * radars in {@code Asia/Shanghai} timezone, and delivers daily digests to enabled external channels.
 */
@Service
public class RadarDigestSchedulerService {

    private static final Logger log = LoggerFactory.getLogger(RadarDigestSchedulerService.class);
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    private final MongoTemplate mongoTemplate;
    private final RadarDigestService radarDigestService;
    private final RadarWorkspaceService radarWorkspaceService;

    @org.springframework.beans.factory.annotation.Autowired
    public RadarDigestSchedulerService(
            MongoTemplate mongoTemplate,
            RadarDigestService radarDigestService
    ) {
        this.mongoTemplate = mongoTemplate;
        this.radarDigestService = radarDigestService;
        this.radarWorkspaceService = null;
    }

    public RadarDigestSchedulerService(
            MongoTemplate mongoTemplate,
            RadarWorkspaceService radarWorkspaceService
    ) {
        this.mongoTemplate = mongoTemplate;
        this.radarDigestService = null;
        this.radarWorkspaceService = radarWorkspaceService;
    }

    @Scheduled(fixedDelayString = "${pulsehub.digest.poll-delay-ms:60000}")
    public void pollAndDeliverDueDigests() {
        String today = LocalDate.now(SHANGHAI_ZONE).toString();
        String nowTime = LocalTime.now(SHANGHAI_ZONE).format(TIME_FORMATTER);

        List<RadarRuleDocument> scheduledRadars = mongoTemplate.find(
                Query.query(Criteria.where("enabled").is(true)
                        .and("digest_schedule_enabled").is(true)),
                RadarRuleDocument.class
        );

        for (RadarRuleDocument radar : scheduledRadars) {
            String scheduleTime = (radar.digestScheduleTime() != null && !radar.digestScheduleTime().isBlank())
                    ? radar.digestScheduleTime()
                    : RadarService.DEFAULT_DIGEST_SCHEDULE_TIME;
            if (nowTime.compareTo(scheduleTime) < 0 || today.equals(radar.lastScheduledDigestDay())) {
                continue;
            }

            Query claimQuery = Query.query(Criteria.where("radar_id").is(radar.radarId())
                    .and("enabled").is(true)
                    .and("digest_schedule_enabled").is(true)
                    .and("last_scheduled_digest_day").ne(today));
            Update claimUpdate = new Update()
                    .set("last_scheduled_digest_day", today)
                    .set("updated_at", Instant.now());

            RadarRuleDocument claimed = mongoTemplate.findAndModify(
                    claimQuery,
                    claimUpdate,
                    FindAndModifyOptions.options().returnNew(true),
                    RadarRuleDocument.class
            );
            if (claimed == null) {
                continue;
            }

            try {
                if (radarDigestService != null) {
                    radarDigestService.deliverDigestToChannels(claimed, false);
                } else if (radarWorkspaceService != null) {
                    radarWorkspaceService.deliverDigestToChannels(claimed, false);
                }
            } catch (Exception ex) {
                log.warn("Scheduled radar digest delivery failed radar_id={} error={}",
                        claimed.radarId(), ex.getMessage());
            }
        }
    }
}
