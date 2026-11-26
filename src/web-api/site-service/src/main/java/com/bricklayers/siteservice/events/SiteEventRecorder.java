package com.bricklayers.siteservice.events;

import com.bricklayers.common.events.SiteEvent;
import com.bricklayers.siteservice.domain.OutboxEvent;
import com.bricklayers.siteservice.domain.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;


@Component
@RequiredArgsConstructor
public class SiteEventRecorder {

    private final OutboxEventRepository outbox;
    private final JsonMapper json;

    public void record(SiteEvent event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException("An event must be recorded inside the business transaction");
        }
        outbox.save(OutboxEvent.builder()
                .id(event.eventId())
                .routingKey(event.type().routingKey())
                .payload(json.writeValueAsString(event))
                .createdAt(LocalDateTime.now())
                .build());
    }
}
