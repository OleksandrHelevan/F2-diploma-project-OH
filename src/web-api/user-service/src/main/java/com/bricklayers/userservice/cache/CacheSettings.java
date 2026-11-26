package com.bricklayers.userservice.cache;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("app.cache")
public record CacheSettings(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("300") long ttlSeconds,
        @DefaultValue("none") Protection protection,
        @DefaultValue("10") int jitterPercent,
        @DefaultValue("0") long negativeTtlSeconds,
        @DefaultValue("5000") long lockTtlMs,
        @DefaultValue("3000") long lockWaitMs,
        @DefaultValue("30") long staleWindowSeconds,
        @DefaultValue("0") long loaderDelayMs,
        @DefaultValue("1") int breakerThreshold
) {

    public enum Protection { NONE, SINGLE_FLIGHT, LOCK, SWR }

    public static CacheSettings defaults(boolean enabled, long ttlSeconds) {
        return new CacheSettings(enabled, ttlSeconds, Protection.NONE, 10, 0, 5000, 3000, 30, 0, 1);
    }
}
