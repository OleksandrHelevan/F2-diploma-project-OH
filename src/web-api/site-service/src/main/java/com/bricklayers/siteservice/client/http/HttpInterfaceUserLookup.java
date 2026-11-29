package com.bricklayers.siteservice.client.http;

import com.bricklayers.siteservice.client.RemoteUser;
import com.bricklayers.siteservice.client.UserDirectoryRejectedException;
import com.bricklayers.siteservice.client.UserDirectoryUnavailableException;
import com.bricklayers.siteservice.client.UserLookup;
import com.bricklayers.siteservice.client.UserNotFoundException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import java.util.UUID;

public class HttpInterfaceUserLookup implements UserLookup {
    private final UserDirectoryHttpApi api;

    public HttpInterfaceUserLookup(UserDirectoryHttpApi api) {
        this.api = api;
    }

    @Override
    public RemoteUser find(UUID userId, String accessToken) {
        try {
            RemoteUser user = api.getUser(userId, "Bearer " + accessToken);
            if (user == null) {
                throw new UserDirectoryUnavailableException("HTTP interface", new IllegalStateException("empty body"));
            }
            return user;
        } catch (HttpClientErrorException.NotFound notFound) {
            throw new UserNotFoundException(userId);
        } catch (HttpClientErrorException rejected) {
            throw new UserDirectoryRejectedException("HTTP interface", rejected);
        } catch (RestClientException failure) {
            throw new UserDirectoryUnavailableException("HTTP interface", failure);
        }
    }
}
