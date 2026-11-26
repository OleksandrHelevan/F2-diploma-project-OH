package com.bricklayers.notificationservice.messaging;

import com.bricklayers.common.events.SiteEvent;
import com.bricklayers.common.events.SiteEventType;
import com.bricklayers.notificationservice.notification.NotificationDispatcher;
import com.bricklayers.notificationservice.notification.NotificationOutboxRepository;
import com.bricklayers.notificationservice.notification.NotificationService;
import com.bricklayers.notificationservice.notification.NotificationTemplates;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SiteEventHandlerTest {
    private final NotificationOutboxRepository repository = mock(NotificationOutboxRepository.class);
    private final NotificationDispatcher dispatcher = mock(NotificationDispatcher.class);
    private final Set<UUID> stored = new HashSet<>();
    private SiteEventHandler handler;

    @BeforeEach
    void setUp() {
        when(repository.insertIfAbsent(any(UUID.class), anyString(), anyString(), anyString(), anyString(),
                any(LocalDateTime.class)))
                .thenAnswer(call -> stored.add(call.getArgument(0)) ? 1 : 0);
        handler = new SiteEventHandler(new NotificationService(repository, dispatcher, new NotificationTemplates()));
    }

    @Test
    void firstDeliveryStoresOneNotificationAndSchedulesItsDelivery() {
        SiteEvent event = event(SiteEventType.SITE_REGISTERED);

        NotificationService.Accepted accepted = handler.handle(event);

        assertThat(accepted.duplicate()).isFalse();
        assertThat(accepted.id()).isEqualTo(event.eventId());
        assertThat(stored).containsExactly(event.eventId());
        verify(dispatcher).dispatch(event.eventId());
    }

    @Test
    void redeliveredEventIsIgnored() {
        SiteEvent event = event(SiteEventType.SITE_STATUS_CHANGED);

        handler.handle(event);
        NotificationService.Accepted second = handler.handle(event);

        assertThat(second.duplicate()).isTrue();
        assertThat(stored).hasSize(1);
        verify(repository, times(2)).insertIfAbsent(eq(event.eventId()), anyString(), eq("ivan@example.com"),
                anyString(), anyString(), any(LocalDateTime.class));
        verify(dispatcher, times(1)).dispatch(event.eventId());
    }

    @Test
    void differentEventsAreStoredSeparately() {
        handler.handle(event(SiteEventType.SITE_REGISTERED));
        handler.handle(event(SiteEventType.FOREMAN_REASSIGNED));

        assertThat(stored).hasSize(2);
    }

    @Test
    void eventWithoutRecipientIsInvalid() {
        SiteEvent broken = new SiteEvent(UUID.randomUUID(), SiteEventType.SITE_REGISTERED, Instant.now(),
                UUID.randomUUID(), "Block A", "Kyiv", "PLANNED", null, "Ivan", " ", null);

        assertThatThrownBy(() -> handler.handle(broken)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listenerParsesJsonAndRejectsGarbageWithoutRequeue() {
        JsonMapper json = JsonMapper.builder().build();
        SiteEventListener listener = new SiteEventListener(json, handler);
        SiteEvent event = event(SiteEventType.SITE_REGISTERED);

        listener.onMessage(json.writeValueAsString(event));
        assertThat(stored).containsExactly(event.eventId());

        assertThatThrownBy(() -> listener.onMessage("{not json"))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
        assertThatThrownBy(() -> listener.onMessage("{\"eventId\":null}"))
                .isInstanceOf(AmqpRejectAndDontRequeueException.class);
    }

    private static SiteEvent event(SiteEventType type) {
        return new SiteEvent(UUID.randomUUID(), type, Instant.now(), UUID.randomUUID(), "Block A", "Kyiv, Khreshchatyk 1",
                "IN_PROGRESS", "PLANNED", "Ivan Petrenko", "ivan@example.com", "Petro Sydorenko");
    }
}
