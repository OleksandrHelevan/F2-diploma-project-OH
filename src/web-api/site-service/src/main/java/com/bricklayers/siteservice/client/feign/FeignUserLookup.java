package com.bricklayers.siteservice.client.feign;

import com.bricklayers.siteservice.client.RemoteUser;
import com.bricklayers.siteservice.client.UserDirectoryRejectedException;
import com.bricklayers.siteservice.client.UserDirectoryUnavailableException;
import com.bricklayers.siteservice.client.UserLookup;
import com.bricklayers.siteservice.client.UserNotFoundException;
import feign.FeignException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@Qualifier(UserLookup.TRANSPORT)
@ConditionalOnProperty(name = "users.client", havingValue = "feign")
public class FeignUserLookup implements UserLookup {
    private final UserFeignClient client;

    public FeignUserLookup(UserFeignClient client) {
        this.client = client;
    }

    @Override
    public RemoteUser find(UUID userId, String accessToken) {
        try {
            return client.getUser(userId, "Bearer " + accessToken);
        } catch (FeignException.NotFound notFound) {
            throw new UserNotFoundException(userId);
        } catch (FeignException.FeignClientException rejected) {
            throw new UserDirectoryRejectedException("Feign", rejected);
        } catch (FeignException failure) {
            throw new UserDirectoryUnavailableException("Feign", failure);
        }
    }
}
