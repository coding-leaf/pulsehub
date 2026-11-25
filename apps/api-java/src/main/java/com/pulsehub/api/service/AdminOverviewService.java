package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.AdminOverviewResponse;
import com.pulsehub.api.domain.SafetyStatus;
import com.pulsehub.api.repository.DeliveryLogRepository;
import com.pulsehub.api.repository.EventClusterRepository;
import com.pulsehub.api.repository.EventRepository;
import com.pulsehub.api.repository.RadarRuleRepository;
import com.pulsehub.api.repository.UserRepository;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;

/**
 * Provides lightweight Slice 2 RBAC-protected overview counts for administrators.
 */
@Service
public class AdminOverviewService {

    private final UserRepository userRepository;
    private final RadarRuleRepository radarRuleRepository;
    private final DeliveryLogRepository deliveryLogRepository;
    private final EventRepository eventRepository;
    private final EventClusterRepository eventClusterRepository;

    public AdminOverviewService(
            UserRepository userRepository,
            RadarRuleRepository radarRuleRepository,
            DeliveryLogRepository deliveryLogRepository,
            EventRepository eventRepository,
            EventClusterRepository eventClusterRepository
    ) {
        this.userRepository = userRepository;
        this.radarRuleRepository = radarRuleRepository;
        this.deliveryLogRepository = deliveryLogRepository;
        this.eventRepository = eventRepository;
        this.eventClusterRepository = eventClusterRepository;
    }

    public AdminOverviewResponse getOverview() {
        Instant since24h = Instant.now().minus(Duration.ofHours(24));
        return new AdminOverviewResponse(
                userRepository.count(),
                radarRuleRepository.countByEnabledTrue(),
                deliveryLogRepository.countByStatusAndCreatedAtGreaterThanEqual("sent", since24h),
                eventRepository.countBySafetyStatus(SafetyStatus.PASSED.getValue()),
                eventClusterRepository.countBySafetyStatus(SafetyStatus.BLOCKED.getValue())
        );
    }
}
