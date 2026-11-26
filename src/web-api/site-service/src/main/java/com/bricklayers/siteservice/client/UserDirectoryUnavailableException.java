package com.bricklayers.siteservice.client;

public class UserDirectoryUnavailableException extends RuntimeException {
    public UserDirectoryUnavailableException(String transport, Throwable cause) {
        super("user-service (" + transport + ") is unavailable: " + cause.getMessage(), cause);
    }
}
