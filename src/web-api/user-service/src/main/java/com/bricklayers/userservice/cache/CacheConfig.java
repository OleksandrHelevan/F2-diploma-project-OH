package com.bricklayers.userservice.cache;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(CacheSettings.class)
public class CacheConfig {
}
