package com.bricklayers.notificationservice.messaging;

import com.bricklayers.common.events.SiteEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class SiteEventListener {
    private final JsonMapper json;
    private final SiteEventHandler handler;

    @RabbitListener(queues = SiteEventTopology.QUEUE)
    public void onMessage(String payload) {
        SiteEvent event;
        try {
            event = json.readValue(payload, SiteEvent.class);
        } catch (RuntimeException unreadable) {
            throw new AmqpRejectAndDontRequeueException("Unreadable site event: " + unreadable.getMessage(), unreadable);
        }
        try {
            handler.handle(event);
        } catch (IllegalArgumentException invalid) {
            throw new AmqpRejectAndDontRequeueException(invalid.getMessage(), invalid);
        }
    }
}
