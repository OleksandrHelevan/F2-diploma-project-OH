package com.bricklayers.siteservice.events;

import com.bricklayers.common.events.SiteEvents;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitConfig {
    @Bean
    TopicExchange siteEventsExchange() {
        return new TopicExchange(SiteEvents.EXCHANGE, true, false);
    }
}
