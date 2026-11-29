package com.bricklayers.siteservice.client.resilience;

import com.bricklayers.siteservice.client.RemoteUser;
import com.bricklayers.siteservice.client.UserDirectoryCircuitOpenException;
import com.bricklayers.siteservice.client.UserDirectoryRejectedException;
import com.bricklayers.siteservice.client.UserDirectoryUnavailableException;
import com.bricklayers.siteservice.client.UserLookup;
import com.bricklayers.siteservice.client.UserNotFoundException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.springboot.circuitbreaker.autoconfigure.CircuitBreakerAutoConfiguration;
import io.github.resilience4j.springboot.retry.autoconfigure.RetryAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Real Spring AOP + Resilience4j auto-configuration around the decorator, the transport is a mock.
 * Numbers mirror application.yml, only the waits are shortened.
 */
class ResilientUserLookupTest {
    private static final String P = "resilience4j.";
    private static final String R = P + "retry.instances.userDirectory.";
    private static final String C = P + "circuitbreaker.instances.userDirectory.";

    private final UserLookup transport = mock(UserLookup.class);
    private final UUID userId = UUID.randomUUID();
    private final RemoteUser user = new RemoteUser(userId, "ivan", "ivan@example.com", "Ivan", "P", "FOREMAN", null, true);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class, RetryAutoConfiguration.class,
                    CircuitBreakerAutoConfiguration.class))
            .withUserConfiguration(ResilienceEventLogging.class)
            .withBean(UserLookup.TRANSPORT, UserLookup.class, () -> transport)
            .withBean(ResilientUserLookup.class, () -> new ResilientUserLookup(transport))
            .withPropertyValues(
                    R + "max-attempts=3",
                    R + "wait-duration=10ms",
                    R + "retry-exceptions[0]=" + UserDirectoryUnavailableException.class.getName(),
                    R + "ignore-exceptions[0]=" + UserNotFoundException.class.getName(),
                    R + "ignore-exceptions[1]=" + UserDirectoryRejectedException.class.getName(),
                    R + "ignore-exceptions[2]=" + UserDirectoryCircuitOpenException.class.getName(),
                    C + "sliding-window-type=COUNT_BASED",
                    C + "sliding-window-size=10",
                    C + "minimum-number-of-calls=5",
                    C + "failure-rate-threshold=50",
                    C + "wait-duration-in-open-state=300ms",
                    C + "permitted-number-of-calls-in-half-open-state=2",
                    C + "record-exceptions[0]=" + UserDirectoryUnavailableException.class.getName(),
                    C + "ignore-exceptions[0]=" + UserNotFoundException.class.getName(),
                    C + "ignore-exceptions[1]=" + UserDirectoryRejectedException.class.getName());

    private static UserDirectoryUnavailableException down() {
        return new UserDirectoryUnavailableException("test", new java.net.ConnectException("refused"));
    }

    @Test
    void transientFailureIsRetriedAndThenSucceeds() {
        when(transport.find(any(), anyString())).thenThrow(down()).thenReturn(user);
        runner.run(context -> {
            UserLookup lookup = context.getBean(ResilientUserLookup.class);
            assertThat(lookup.find(userId, "t")).isEqualTo(user);
            verify(transport, times(2)).find(userId, "t");
        });
    }

    @Test
    void retryGivesUpAfterMaxAttempts() {
        when(transport.find(any(), anyString())).thenThrow(down());
        runner.run(context -> {
            UserLookup lookup = context.getBean(ResilientUserLookup.class);
            assertThatThrownBy(() -> lookup.find(userId, "t")).isInstanceOf(UserDirectoryUnavailableException.class);
            verify(transport, times(3)).find(userId, "t");
        });
    }

    @Test
    void notFoundAndRejectedAreNotRetried() {
        when(transport.find(any(), anyString()))
                .thenThrow(new UserNotFoundException(userId))
                .thenThrow(new UserDirectoryRejectedException("test", new IllegalStateException("403")));
        runner.run(context -> {
            UserLookup lookup = context.getBean(ResilientUserLookup.class);
            assertThatThrownBy(() -> lookup.find(userId, "t")).isInstanceOf(UserNotFoundException.class);
            assertThatThrownBy(() -> lookup.find(userId, "t")).isInstanceOf(UserDirectoryRejectedException.class);
            verify(transport, times(2)).find(userId, "t");
        });
    }

    @Test
    void notFoundDoesNotOpenTheBreaker() {
        when(transport.find(any(), anyString())).thenThrow(new UserNotFoundException(userId));
        runner.run(context -> {
            UserLookup lookup = context.getBean(ResilientUserLookup.class);
            for (int i = 0; i < 10; i++) {
                assertThatThrownBy(() -> lookup.find(userId, "t")).isInstanceOf(UserNotFoundException.class);
            }
            assertThat(breaker(context).getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        });
    }

    @Test
    void breakerOpensRejectsWithOwnExceptionAndClosesAfterSuccessfulProbes() {
        when(transport.find(any(), anyString())).thenThrow(down());
        runner.run(context -> {
            UserLookup lookup = context.getBean(ResilientUserLookup.class);
            // request 1: 3 failed attempts; request 2: attempts 4 and 5 fail, the 5th (= minimum calls, 100% > 50%)
            // opens the breaker, so attempt 6 is rejected without reaching the transport and is not retried
            assertThatThrownBy(() -> lookup.find(userId, "t")).isInstanceOf(UserDirectoryUnavailableException.class);
            assertThatThrownBy(() -> lookup.find(userId, "t")).isInstanceOf(UserDirectoryCircuitOpenException.class);
            verify(transport, times(5)).find(userId, "t");
            assertThat(breaker(context).getState()).isEqualTo(CircuitBreaker.State.OPEN);

            reset(transport);
            assertThatThrownBy(() -> lookup.find(userId, "t"))
                    .isInstanceOf(UserDirectoryCircuitOpenException.class)
                    .isNotInstanceOf(UserDirectoryUnavailableException.class);
            verify(transport, times(0)).find(any(), anyString());

            Thread.sleep(400);   // wait-duration-in-open-state
            when(transport.find(any(), anyString())).thenReturn(user);
            assertThat(lookup.find(userId, "t")).isEqualTo(user);
            assertThat(breaker(context).getState()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
            assertThat(lookup.find(userId, "t")).isEqualTo(user);
            assertThat(breaker(context).getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        });
    }

    private static CircuitBreaker breaker(org.springframework.context.ApplicationContext context) {
        return context.getBean(CircuitBreakerRegistry.class).circuitBreaker(ResilientUserLookup.INSTANCE);
    }
}
