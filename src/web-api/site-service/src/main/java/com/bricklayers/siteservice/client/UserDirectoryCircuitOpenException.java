package com.bricklayers.siteservice.client;

/**
 * Lab 10: the circuit breaker in front of user-service is open, so the call was not even sent.
 * Deliberately not a subclass of {@link UserDirectoryUnavailableException}: it is not a runtime failure of user-service,
 * Retry must not repeat it and the API reports it with its own message.
 */
public class UserDirectoryCircuitOpenException extends RuntimeException {
    public UserDirectoryCircuitOpenException(String message, Throwable cause) {
        super(message, cause);
    }
}
