package com.bricklayers.siteservice.client.http;

import com.bricklayers.siteservice.client.RemoteUser;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.service.annotation.GetExchange;

import java.util.UUID;

public interface UserDirectoryHttpApi {
    @GetExchange("/api/v1/users/{id}")
    RemoteUser getUser(@PathVariable("id") UUID id, @RequestHeader("Authorization") String authorization);
}
