package com.bricklayers.notificationservice.messaging;

import com.bricklayers.common.events.SiteEvents;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SiteEventTopology {
    public static final String QUEUE = "notification.site-events";
    public static final String DEAD_LETTER_EXCHANGE = "notification.site-events.dlx";
    public static final String DEAD_LETTER_QUEUE = "notification.site-events.dlq";

    @Bean
    TopicExchange siteEventsExchange() {
        return new TopicExchange(SiteEvents.EXCHANGE, true, false);
    }

    @Bean
    Queue siteEventsQueue() {
        return QueueBuilder.durable(QUEUE)
                .deadLetterExchange(DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(QUEUE)
                .build();
    }

    @Bean
    Binding siteEventsBinding(Queue siteEventsQueue, TopicExchange siteEventsExchange) {
        return BindingBuilder.bind(siteEventsQueue).to(siteEventsExchange).with(SiteEvents.ALL_EVENTS);
    }

    @Bean
    DirectExchange siteEventsDeadLetterExchange() {
        return new DirectExchange(DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    Queue siteEventsDeadLetterQueue() {
        return QueueBuilder.durable(DEAD_LETTER_QUEUE).build();
    }

    @Bean
    Binding siteEventsDeadLetterBinding(Queue siteEventsDeadLetterQueue, DirectExchange siteEventsDeadLetterExchange) {
        return BindingBuilder.bind(siteEventsDeadLetterQueue).to(siteEventsDeadLetterExchange).with(QUEUE);
    }
}
