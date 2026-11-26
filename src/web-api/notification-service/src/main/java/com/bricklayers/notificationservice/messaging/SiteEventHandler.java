package com.bricklayers.notificationservice.messaging;

import com.bricklayers.common.events.SiteEvent;
import com.bricklayers.common.notification.NotificationRequest;
import com.bricklayers.common.notification.NotificationType;
import com.bricklayers.notificationservice.notification.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class SiteEventHandler {
    private final NotificationService notifications;

    public NotificationService.Accepted handle(SiteEvent event) {
        NotificationRequest request = toRequest(event);
        NotificationService.Accepted accepted = notifications.accept(request);
        if (accepted.duplicate()) {
            log.info("Site event {} ({}) was already processed; redelivery ignored", event.eventId(), event.type());
        } else {
            log.info("Site event {} ({}) turned into a notification for {}", event.eventId(), event.type(),
                    event.foremanEmail());
        }
        return accepted;
    }

    static NotificationRequest toRequest(SiteEvent event) {
        if (event.eventId() == null || event.type() == null || event.foremanEmail() == null
                || event.foremanEmail().isBlank()) {
            throw new IllegalArgumentException("Site event is missing eventId, type or foremanEmail: " + event);
        }
        Map<String, String> params = new HashMap<>();
        put(params, "siteName", event.siteName());
        put(params, "address", event.address());
        put(params, "status", event.status());
        put(params, "previousStatus", event.previousStatus());
        put(params, "foremanName", event.foremanName());
        put(params, "previousForemanName", event.previousForemanName());
        NotificationType type = switch (event.type()) {
            case SITE_REGISTERED -> NotificationType.SITE_REGISTERED;
            case SITE_STATUS_CHANGED -> NotificationType.SITE_STATUS_CHANGED;
            case FOREMAN_REASSIGNED -> NotificationType.FOREMAN_REASSIGNED;
        };
        return new NotificationRequest(event.eventId(), type, event.foremanEmail(), params);
    }

    private static void put(Map<String, String> params, String key, String value) {
        if (value != null) {
            params.put(key, value);
        }
    }
}
