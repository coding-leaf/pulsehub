package com.pulsehub.api.notification;

import com.pulsehub.api.api.dto.NotificationItemResponse;
import com.pulsehub.api.api.dto.NotificationPageResponse;
import com.pulsehub.api.api.dto.NotificationQuery;
import com.pulsehub.api.common.ErrorCode;
import com.pulsehub.api.common.PulseHubException;
import com.pulsehub.api.domain.DeliveryLogDocument;
import com.pulsehub.api.repository.DeliveryLogRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Queries and updates in-app radar match notifications stored in {@code delivery_logs}.
 */
@Service
public class NotificationInboxService {

    private final MongoTemplate mongoTemplate;
    private final DeliveryLogRepository deliveryLogRepository;

    public NotificationInboxService(
            MongoTemplate mongoTemplate,
            DeliveryLogRepository deliveryLogRepository
    ) {
        this.mongoTemplate = mongoTemplate;
        this.deliveryLogRepository = deliveryLogRepository;
    }

    public NotificationPageResponse listNotifications(NotificationQuery query) {
        Criteria criteria = buildInboxCriteria(query);
        long total = mongoTemplate.count(Query.query(criteria), DeliveryLogDocument.class);
        long unreadCount = deliveryLogRepository.countByUserIdAndChannelTypeAndReadAtIsNull(query.userId(), "in_app");

        if (total == 0L) {
            return new NotificationPageResponse(query.page(), query.pageSize(), 0L, unreadCount, List.of());
        }

        long offset = (long) (query.page() - 1) * query.pageSize();
        Query pageQuery = Query.query(criteria)
                .with(Sort.by(Sort.Order.desc("created_at")))
                .skip(offset)
                .limit(query.pageSize());

        List<NotificationItemResponse> items = mongoTemplate.find(pageQuery, DeliveryLogDocument.class).stream()
                .map(NotificationInboxService::toItemResponse)
                .toList();

        return new NotificationPageResponse(query.page(), query.pageSize(), total, unreadCount, items);
    }

    public void markRead(String userId, String deliveryId) {
        DeliveryLogDocument doc = deliveryLogRepository.findByDeliveryIdAndUserId(deliveryId, userId)
                .orElseThrow(() -> new PulseHubException(ErrorCode.NOT_FOUND, "notification not found"));
        if (doc.readAt() != null) {
            return;
        }
        mongoTemplate.updateFirst(
                Query.query(Criteria.where("delivery_id").is(deliveryId).and("user_id").is(userId)),
                new Update().set("read_at", Instant.now()),
                DeliveryLogDocument.class
        );
    }

    public void markAllRead(String userId) {
        mongoTemplate.updateMulti(
                Query.query(Criteria.where("user_id").is(userId)
                        .and("channel_type").is("in_app")
                        .and("read_at").is(null)),
                new Update().set("read_at", Instant.now()),
                DeliveryLogDocument.class
        );
    }

    private static Criteria buildInboxCriteria(NotificationQuery query) {
        List<Criteria> parts = new ArrayList<>();
        parts.add(Criteria.where("user_id").is(query.userId()));
        parts.add(Criteria.where("channel_type").is("in_app"));
        if (query.unreadOnly()) {
            parts.add(Criteria.where("read_at").is(null));
        }
        if (query.radarId() != null) {
            parts.add(Criteria.where("radar_id").is(query.radarId()));
        }
        return new Criteria().andOperator(parts.toArray(Criteria[]::new));
    }

    private static NotificationItemResponse toItemResponse(DeliveryLogDocument doc) {
        return new NotificationItemResponse(
                doc.deliveryId(),
                doc.radarId(),
                doc.radarName(),
                doc.eventId(),
                doc.eventTitle(),
                doc.eventSummaryLead(),
                doc.channelKey(),
                doc.matchScore(),
                doc.matchedTerms() != null ? doc.matchedTerms() : List.of(),
                doc.status(),
                doc.readAt() != null,
                doc.readAt(),
                doc.createdAt()
        );
    }
}
