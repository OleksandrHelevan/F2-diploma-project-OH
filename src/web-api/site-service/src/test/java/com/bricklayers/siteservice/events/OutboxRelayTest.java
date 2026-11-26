package com.bricklayers.siteservice.events;

import com.bricklayers.siteservice.domain.OutboxEvent;
import com.bricklayers.siteservice.domain.OutboxEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.transaction.PlatformTransactionManager;

import com.bricklayers.siteservice.sharding.ShardExecutor;
import com.bricklayers.siteservice.sharding.ShardRegistry;

import javax.sql.DataSource;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxRelayTest {
    private final OutboxEventRepository outbox = mock(OutboxEventRepository.class);
    private final SiteEventPublisher publisher = mock(SiteEventPublisher.class);
    private final ShardRegistry registry = new ShardRegistry(List.of("shard-a"), List.of(mock(DataSource.class)));
    private final OutboxRelay relay = new OutboxRelay(outbox, publisher, mock(PlatformTransactionManager.class), registry,
            new ShardExecutor(registry), 50);

    @Test
    void sendsCommittedRowsInOrderAndMarksThemPublished() {
        OutboxEvent first = row("site.registered");
        OutboxEvent second = row("site.status-changed");
        when(outbox.lockUnpublished(50)).thenReturn(List.of(first, second));

        int sent = relay.sendBatch();

        assertThat(sent).isEqualTo(2);
        assertThat(first.getPublishedAt()).isNotNull();
        assertThat(second.getPublishedAt()).isNotNull();
        verify(publisher).publish(eq(first.getId()), eq("site.registered"), anyString());
        verify(publisher).publish(eq(second.getId()), eq("site.status-changed"), anyString());
    }

    @Test
    void brokerOutageLeavesTheRowsInTheOutboxAndKeepsTheOrder() {
        OutboxEvent first = row("site.registered");
        OutboxEvent second = row("site.status-changed");
        when(outbox.lockUnpublished(50)).thenReturn(List.of(first, second));
        doThrow(new AmqpConnectException(new IOException("broker is down")))
                .when(publisher).publish(eq(first.getId()), anyString(), anyString());

        int sent = relay.sendBatch();

        assertThat(sent).isZero();
        assertThat(first.getPublishedAt()).isNull();
        assertThat(second.getPublishedAt()).isNull();
        verify(publisher, never()).publish(eq(second.getId()), anyString(), anyString());
    }

    @Test
    void nothingToDoWhenTheOutboxIsEmpty() {
        when(outbox.lockUnpublished(50)).thenReturn(List.of());

        assertThat(relay.sendBatch()).isZero();
        verify(publisher, never()).publish(org.mockito.ArgumentMatchers.any(), anyString(), anyString());
    }

    private static OutboxEvent row(String routingKey) {
        return OutboxEvent.builder().id(UUID.randomUUID()).routingKey(routingKey).payload("{}")
                .createdAt(LocalDateTime.now()).build();
    }
}
