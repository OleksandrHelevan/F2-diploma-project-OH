package com.bricklayers.siteservice.client.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.core.registry.EntryAddedEvent;
import io.github.resilience4j.core.registry.EntryRemovedEvent;
import io.github.resilience4j.core.registry.EntryReplacedEvent;
import io.github.resilience4j.core.registry.RegistryEventConsumer;
import io.github.resilience4j.retry.Retry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Lab 10, task 1f: one log line per retry attempt and one per circuit breaker state change.
 * The consumers are attached when the registry creates an instance, so they also cover lazily created ones.
 */
@Slf4j
@Configuration
public class ResilienceEventLogging {

    @Bean
    RegistryEventConsumer<Retry> retryEventLogger() {
        return new RegistryEventConsumer<>() {
            @Override
            public void onEntryAddedEvent(EntryAddedEvent<Retry> added) {
                Retry retry = added.getAddedEntry();
                retry.getEventPublisher()
                        .onRetry(event -> log.warn("Retry '{}': attempt {} failed ({}), next attempt in {} ms",
                                event.getName(), event.getNumberOfRetryAttempts(), describe(event.getLastThrowable()),
                                event.getWaitInterval().toMillis()))
                        .onError(event -> log.warn("Retry '{}': giving up after {} attempt(s): {}",
                                event.getName(), event.getNumberOfRetryAttempts(), describe(event.getLastThrowable())))
                        .onSuccess(event -> log.info("Retry '{}': succeeded after {} retry attempt(s)",
                                event.getName(), event.getNumberOfRetryAttempts()));
            }

            @Override
            public void onEntryRemovedEvent(EntryRemovedEvent<Retry> removed) {
            }

            @Override
            public void onEntryReplacedEvent(EntryReplacedEvent<Retry> replaced) {
            }
        };
    }

    @Bean
    RegistryEventConsumer<CircuitBreaker> circuitBreakerEventLogger() {
        return new RegistryEventConsumer<>() {
            @Override
            public void onEntryAddedEvent(EntryAddedEvent<CircuitBreaker> added) {
                CircuitBreaker breaker = added.getAddedEntry();
                breaker.getEventPublisher()
                        .onStateTransition(event -> log.warn("CircuitBreaker '{}': {} -> {} (failure rate {}%, buffered calls {})",
                                event.getCircuitBreakerName(),
                                event.getStateTransition().getFromState(), event.getStateTransition().getToState(),
                                breaker.getMetrics().getFailureRate(), breaker.getMetrics().getNumberOfBufferedCalls()))
                        .onCallNotPermitted(event -> log.info("CircuitBreaker '{}': call rejected, breaker is {}",
                                event.getCircuitBreakerName(), breaker.getState()));
            }

            @Override
            public void onEntryRemovedEvent(EntryRemovedEvent<CircuitBreaker> removed) {
            }

            @Override
            public void onEntryReplacedEvent(EntryReplacedEvent<CircuitBreaker> replaced) {
            }
        };
    }

    private static String describe(Throwable failure) {
        if (failure == null) {
            return "-";
        }
        return failure.getClass().getSimpleName() + ": " + failure.getMessage();
    }
}
