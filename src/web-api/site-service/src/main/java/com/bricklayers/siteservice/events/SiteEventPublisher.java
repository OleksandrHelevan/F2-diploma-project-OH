package com.bricklayers.siteservice.events;

import java.util.UUID;

public interface SiteEventPublisher {
    void publish(UUID eventId, String routingKey, String jsonPayload);
}
