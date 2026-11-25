package com.pulsehub.api.service;

import com.pulsehub.api.api.dto.ChannelResponse;
import com.pulsehub.api.domain.ChannelDocument;
import com.pulsehub.api.repository.ChannelRepository;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Provides enabled compliance channels ordered by {@code sort_order}.
 */
@Service
public class ChannelService {

    private final ChannelRepository channelRepository;

    public ChannelService(ChannelRepository channelRepository) {
        this.channelRepository = channelRepository;
    }

    public List<ChannelResponse> listEnabledChannels() {
        return channelRepository.findByEnabledTrueOrderBySortOrderAsc().stream()
                .map(ChannelService::toResponse)
                .toList();
    }

    private static ChannelResponse toResponse(ChannelDocument doc) {
        return new ChannelResponse(
                doc.channelKey(),
                doc.displayName(),
                doc.description(),
                doc.sortOrder(),
                doc.enabled()
        );
    }
}
