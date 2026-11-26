package com.bricklayers.siteservice.events;

import com.bricklayers.common.events.SiteEvent;
import com.bricklayers.common.events.SiteEventType;
import com.bricklayers.common.events.SiteEvents;
import com.bricklayers.siteservice.client.RemoteUser;
import com.bricklayers.siteservice.client.UserLookup;
import com.bricklayers.siteservice.domain.ConstructionSite;
import com.bricklayers.siteservice.domain.SiteRepository;
import com.bricklayers.siteservice.domain.SiteStatus;
import com.bricklayers.siteservice.dto.CreateSiteRequest;
import com.bricklayers.siteservice.service.InvalidStatusTransitionException;
import com.bricklayers.siteservice.service.SiteService;
import com.bricklayers.siteservice.sharding.ShardRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = "app.outbox.relay-interval=200ms")
class SiteEventsIT {
    static final String QUEUE = "it.site-events";

    @Container
    static final PostgreSQLContainer SHARD_A = new PostgreSQLContainer("postgres:16-alpine");

    @Container
    static final PostgreSQLContainer SHARD_B = new PostgreSQLContainer("postgres:16-alpine");

    @DynamicPropertySource
    static void shards(DynamicPropertyRegistry registry) {
        registry.add("app.sharding.active-shards", () -> 2);
        registry.add("app.sharding.shards[0].name", () -> "shard-a");
        registry.add("app.sharding.shards[1].name", () -> "shard-b");
        registry.add("app.sharding.shards[0].url", SHARD_A::getJdbcUrl);
        registry.add("app.sharding.shards[0].username", SHARD_A::getUsername);
        registry.add("app.sharding.shards[0].password", SHARD_A::getPassword);
        registry.add("app.sharding.shards[1].url", SHARD_B::getJdbcUrl);
        registry.add("app.sharding.shards[1].username", SHARD_B::getUsername);
        registry.add("app.sharding.shards[1].password", SHARD_B::getPassword);
    }

    @Container
    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.0-management-alpine");

    @MockitoBean private UserLookup users;
    @MockitoSpyBean private SiteEventRecorder recorder;

    @Autowired private SiteService service;
    @Autowired private SiteRepository sites;
    @Autowired private ShardRegistry shardRegistry;
    @Autowired private RabbitTemplate rabbit;
    @Autowired private RabbitAdmin admin;
    @Autowired private JsonMapper json;

    private final RemoteUser ivan = new RemoteUser(UUID.randomUUID(), "ivan", "ivan@example.com", "Ivan", "Petrenko",
            "FOREMAN", UUID.randomUUID(), true);

    @BeforeEach
    void cleanUp() {
        reset(recorder);
        admin.declareQueue(new Queue(QUEUE, true));
        admin.declareBinding(new Binding(QUEUE, Binding.DestinationType.QUEUE, SiteEvents.EXCHANGE, SiteEvents.ALL_EVENTS, null));
        admin.purgeQueue(QUEUE, false);
        for (int shard = 0; shard < shardRegistry.size(); shard++) {
            shardRegistry.jdbc(shard).update("DELETE FROM outbox_event");
            shardRegistry.jdbc(shard).update("DELETE FROM construction_site");
        }
        when(users.find(ivan.id(), "token")).thenReturn(ivan);
    }

    @Test
    void oneActionPublishesOneEventAfterCommit() {
        ConstructionSite site = service.register(new CreateSiteRequest("Block A", "Kyiv", ivan.id()), "token");

        String payload = receive();
        SiteEvent event = json.readValue(payload, SiteEvent.class);
        assertThat(event.type()).isEqualTo(SiteEventType.SITE_REGISTERED);
        assertThat(event.siteId()).isEqualTo(site.getId());
        assertThat(event.foremanEmail()).isEqualTo("ivan@example.com");
        assertThat(rabbit.receiveAndConvert(QUEUE, 1500)).as("no second message").isNull();

        await().untilAsserted(() -> assertThat(count("SELECT count(*) FROM outbox_event WHERE published_at IS NOT NULL")).isEqualTo(1));
    }

    @Test
    void illegalTransitionPublishesNothing() {
        ConstructionSite site = service.register(new CreateSiteRequest("Block A", "Kyiv", ivan.id()), "token");
        receive();

        assertThatThrownBy(() -> service.changeStatus(site.getId(), SiteStatus.COMPLETED))
                .isInstanceOf(InvalidStatusTransitionException.class);

        assertThat(rabbit.receiveAndConvert(QUEUE, 1500)).isNull();
        assertThat(count("SELECT count(*) FROM outbox_event")).isEqualTo(1);
    }

    @Test
    void rollbackLeavesNeitherTheSiteNorTheEvent() {
        doThrow(new IllegalStateException("outbox insert failed")).when(recorder).record(any());

        assertThatThrownBy(() -> service.register(new CreateSiteRequest("Block A", "Kyiv", ivan.id()), "token"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(sites.count()).isZero();
        assertThat(count("SELECT count(*) FROM outbox_event")).isZero();
        assertThat(rabbit.receiveAndConvert(QUEUE, 1500)).isNull();
    }

    @Test
    void eventsWaitInTheDurableQueueWhileNobodyConsumes() {
        ConstructionSite site = service.register(new CreateSiteRequest("Block A", "Kyiv", ivan.id()), "token");
        service.changeStatus(site.getId(), SiteStatus.IN_PROGRESS);

        await().untilAsserted(() -> assertThat(
                ((Number) admin.getQueueProperties(QUEUE).get("QUEUE_MESSAGE_COUNT")).intValue()).isEqualTo(2));
        assertThat(json.readValue(receive(), SiteEvent.class).type()).isEqualTo(SiteEventType.SITE_REGISTERED);
        assertThat(json.readValue(receive(), SiteEvent.class).type()).isEqualTo(SiteEventType.SITE_STATUS_CHANGED);
    }

    private long count(String sql) {
        long total = 0;
        for (int shard = 0; shard < shardRegistry.size(); shard++) {
            total += shardRegistry.jdbc(shard).queryForObject(sql, Long.class);
        }
        return total;
    }

    private String receive() {
        Object body = rabbit.receiveAndConvert(QUEUE, 10_000);
        assertThat(body).as("a message arrives within 10 s").isNotNull();
        return body instanceof byte[] bytes ? new String(bytes, java.nio.charset.StandardCharsets.UTF_8) : body.toString();
    }
}
