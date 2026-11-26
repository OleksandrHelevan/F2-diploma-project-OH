package com.bricklayers.siteservice.client.feign;

import feign.Request;
import org.springframework.context.annotation.Bean;

import java.util.concurrent.TimeUnit;

public class UserFeignConfig {
    @Bean
    Request.Options userDirectoryRequestOptions() {
        return new Request.Options(1, TimeUnit.SECONDS, 2, TimeUnit.SECONDS, true);
    }
}
