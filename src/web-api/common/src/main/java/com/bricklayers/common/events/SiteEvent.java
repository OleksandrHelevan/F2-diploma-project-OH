package com.bricklayers.common.events;

import java.time.Instant;
import java.util.UUID;

public record SiteEvent(
        UUID eventId,
        SiteEventType type,
        Instant occurredAt,
        UUID siteId,
        String siteName,
        String address,
        String status,
        String previousStatus,
        String foremanName,
        String foremanEmail,
        String previousForemanName
) {
}
