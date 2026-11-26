package com.bricklayers.siteservice.client;

import java.util.UUID;

public interface UserLookup {
    RemoteUser find(UUID userId, String accessToken);
}
