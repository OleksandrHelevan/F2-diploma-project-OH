package com.bricklayers.siteservice.events;

import com.bricklayers.siteservice.domain.OutboxEvent;
import com.bricklayers.siteservice.domain.OutboxEventRepository;
import lombok.extern.slf4j.Slf4j;
import com.bricklayers.siteservice.sharding.ShardExecutor;
import com.bricklayers.siteservice.sharding.ShardRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Slf4j
@Component
@ConditionalOnProperty(name = "app.outbox.relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {
    private final OutboxEventRepository outbox;
    private final SiteEventPublisher publisher;
    private final TransactionTemplate transaction;
    private final int batchSize;
    private final ShardRegistry registry;
    private final ShardExecutor shards;

    public OutboxRelay(OutboxEventRepository outbox, SiteEventPublisher publisher,
                       PlatformTransactionManager transactionManager, ShardRegistry registry, ShardExecutor shards,
                       @Value("${app.outbox.batch-size:50}") int batchSize) {
        this.registry = registry;
        this.shards = shards;
        this.outbox = outbox;
        this.publisher = publisher;
        this.transaction = new TransactionTemplate(transactionManager);
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${app.outbox.relay-interval:500ms}")
    public void relay() {
        for (int shard = 0; shard < registry.size(); shard++) {
            try {
                Integer sent = shards.write(shard, () -> transaction.execute(status -> sendBatch()));
                if (sent != null && sent > 0) {
                    log.info("Published {} site event(s) from {} to the broker", sent, registry.name(shard));
                }
            } catch (RuntimeException failure) {
                log.warn("Outbox relay of {} failed, will retry: {}", registry.name(shard), failure.toString());
            }
        }
    }

    int sendBatch() {
        List<OutboxEvent> batch = outbox.lockUnpublished(batchSize);
        int sent = 0;
        for (OutboxEvent event : batch) {
            try {
                publisher.publish(event.getId(), event.getRoutingKey(), event.getPayload());
            } catch (RuntimeException brokerProblem) {
                log.warn("Broker did not accept event {} ({}); {} event(s) wait in the outbox: {}", event.getId(),
                        event.getRoutingKey(), batch.size() - sent, brokerProblem.toString());
                break;
            }
            event.markPublished();
            sent++;
        }
        return sent;
    }
}
