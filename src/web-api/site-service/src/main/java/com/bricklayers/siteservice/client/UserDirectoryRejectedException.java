package com.bricklayers.siteservice.client;

/**
 * user-service answered, but refused the call (401/403, UNAUTHENTICATED, PERMISSION_DENIED, INVALID_ARGUMENT).
 * Still a 503 for our client, but a repeat would get the same answer, so Retry and the circuit breaker ignore it.
 */
public class UserDirectoryRejectedException extends UserDirectoryUnavailableException {
    public UserDirectoryRejectedException(String transport, Throwable cause) {
        super(transport, cause);
    }
}
