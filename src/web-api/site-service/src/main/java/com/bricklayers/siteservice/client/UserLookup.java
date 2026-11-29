package com.bricklayers.siteservice.client;

import java.util.UUID;

public interface UserLookup {
    /** Qualifier of the transport adapter (http / feign / grpc) that the Lab 10 resilient decorator wraps. */
    String TRANSPORT = "userLookupTransport";

    RemoteUser find(UUID userId, String accessToken);
}
