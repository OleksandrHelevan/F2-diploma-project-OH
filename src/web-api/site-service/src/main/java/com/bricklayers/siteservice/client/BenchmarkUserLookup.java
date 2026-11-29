package com.bricklayers.siteservice.client;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@Qualifier(UserLookup.TRANSPORT)
@ConditionalOnProperty(name = "users.client", havingValue = "benchmark")
public class BenchmarkUserLookup implements UserLookup {

    @Override
    public RemoteUser find(UUID userId, String accessToken) {
        return new RemoteUser(userId, "bench", "bench@load.test", "Bench", "Foreman", "FOREMAN", userId, true);
    }
}
