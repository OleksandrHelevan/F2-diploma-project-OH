package com.bricklayers.siteservice.client.feign;

import com.bricklayers.siteservice.client.RemoteUser;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.UUID;

@FeignClient(name = "user-directory", url = "${users.rest.url}", configuration = UserFeignConfig.class)
public interface UserFeignClient {
    @GetMapping("/api/v1/users/{id}")
    RemoteUser getUser(@PathVariable("id") UUID id, @RequestHeader("Authorization") String authorization);
}
