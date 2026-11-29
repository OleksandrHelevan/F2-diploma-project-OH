package com.bricklayers.siteservice.client.resilience;

import com.bricklayers.siteservice.client.RemoteUser;
import com.bricklayers.siteservice.client.UserDirectoryCircuitOpenException;
import com.bricklayers.siteservice.client.UserLookup;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Lab 10 decorator of the {@link UserLookup} port. It wraps whichever transport Lab 9 selected (http / feign / grpc)
 * and is the only class that knows about Resilience4j: SiteService and the controllers still see a plain UserLookup.
 * <p>
 * Aspect order (Resilience4j default): Retry( CircuitBreaker( transport ) ). Every attempt passes the breaker, so
 * failed attempts count towards opening it, and an open breaker stops further attempts immediately.
 * All numbers live in application.yml under {@code resilience4j.*.instances.userDirectory}.
 */
@Slf4j
@Primary
@Component
public class ResilientUserLookup implements UserLookup {
    static final String INSTANCE = "userDirectory";

    private final UserLookup transport;

    public ResilientUserLookup(@Qualifier(UserLookup.TRANSPORT) UserLookup transport) {
        this.transport = transport;
        log.info("user-service calls go through Retry + CircuitBreaker '{}' around {}", INSTANCE,
                transport.getClass().getSimpleName());
    }

    @Override
    @Retry(name = INSTANCE)
    @CircuitBreaker(name = INSTANCE, fallbackMethod = "circuitOpen")
    public RemoteUser find(UUID userId, String accessToken) {
        return transport.find(userId, accessToken);
    }

    /**
     * Fallback only for the "rejected by an open breaker" case; every other exception has no matching fallback
     * and propagates unchanged (404 stays 422, a real failure stays "unavailable").
     */
    @SuppressWarnings("unused")
    private RemoteUser circuitOpen(UUID userId, String accessToken, CallNotPermittedException rejected) {
        throw new UserDirectoryCircuitOpenException(
                "user-service is temporarily switched off by the circuit breaker after repeated failures; "
                        + "calls are not sent until the breaker lets probe requests through", rejected);
    }

    UserLookup transport() {
        return transport;
    }
}
