package com.bricklayers.userservice.cache;

import com.bricklayers.userservice.dto.UserDto;
import com.bricklayers.userservice.exception.UserNotFoundException;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

@Slf4j
@Component
public class UserProfileCache {

    public static final String HEADER = "X-Cache";
    static final String PREFIX = "user:profile:v1:";
    static final String LOCK_PREFIX = "user:profile:lock:";
    static final String MISSING = "__missing__";

    private static final DefaultRedisScript<Long> RELEASE_LOCK = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final CacheSettings settings;
    private final CacheStats stats;
    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final Duration ttl;
    private final long retryAfterNanos;
    private final ConcurrentHashMap<String, CompletableFuture<UserDto>> inFlight = new ConcurrentHashMap<>();
    private final ExecutorService refreshExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private volatile long bypassUntilNanos = System.nanoTime();
    private final java.util.concurrent.atomic.AtomicInteger consecutiveFailures = new java.util.concurrent.atomic.AtomicInteger();

    @Autowired
    public UserProfileCache(StringRedisTemplate redis, JsonMapper json, CacheSettings settings, CacheStats stats,
                            ObjectProvider<JdbcTemplate> jdbc) {
        this(redis, json, settings, stats, jdbc.getIfAvailable(), Duration.ofSeconds(5));
    }

    public UserProfileCache(StringRedisTemplate redis, JsonMapper json, boolean enabled, long ttlSeconds) {
        this(redis, json, CacheSettings.defaults(enabled, ttlSeconds), new CacheStats(), null, Duration.ofSeconds(5));
    }

    UserProfileCache(StringRedisTemplate redis, JsonMapper json, boolean enabled, long ttlSeconds,
                     Duration retryAfter) {
        this(redis, json, CacheSettings.defaults(enabled, ttlSeconds), new CacheStats(), null, retryAfter);
    }

    UserProfileCache(StringRedisTemplate redis, JsonMapper json, CacheSettings settings, CacheStats stats,
                     JdbcTemplate jdbc, Duration retryAfter) {
        if (settings.ttlSeconds() < 1 || settings.ttlSeconds() > 86_400) {
            throw new IllegalArgumentException("CACHE_TTL_SECONDS must be between 1 and 86400");
        }
        this.redis = redis;
        this.json = json;
        this.settings = settings;
        this.stats = stats;
        this.jdbc = jdbc;
        this.enabled = settings.enabled();
        this.ttl = Duration.ofSeconds(settings.ttlSeconds());
        this.retryAfterNanos = retryAfter.toNanos();
    }

    public static String idKey(UUID id) {
        return PREFIX + "id:" + id;
    }

    public static String keycloakKey(String keycloakId) {
        return PREFIX + "kc:" + keycloakId;
    }

    public CacheSettings settings() {
        return settings;
    }

    public CacheStats stats() {
        return stats;
    }

    public UserDto byId(UUID id, Supplier<UserDto> database) {
        return read(idKey(id), database);
    }

    public UserDto byKeycloakId(String keycloakId, Supplier<UserDto> database) {
        return read(keycloakKey(keycloakId), database);
    }

    private UserDto read(String key, Supplier<UserDto> database) {
        if (!enabled || System.nanoTime() - bypassUntilNanos < 0) {
            stats.bypass.incrementAndGet();
            report("BYPASS");
            return database.get();
        }
        try {
            String cached = redis.opsForValue().get(key);
            redisWorked();
            if (cached != null) {
                return fromCache(key, cached, database);
            }
        } catch (UserNotFoundException missing) {
            throw missing;
        } catch (RuntimeException exception) {
            log.debug("User profile cache unavailable, reading PostgreSQL", exception);
            openCircuit();
            stats.bypass.incrementAndGet();
            report("BYPASS");
            return database.get();
        }
        stats.misses.incrementAndGet();
        return switch (settings.protection()) {
            case NONE -> loadAndStore(key, database);
            case SINGLE_FLIGHT, SWR -> singleFlight(key, database);
            case LOCK -> withDistributedLock(key, database);
        };
    }

    private UserDto fromCache(String key, String cached, Supplier<UserDto> database) {
        if (MISSING.equals(cached)) {
            stats.negativeHits.incrementAndGet();
            report("NEGATIVE");
            throw new UserNotFoundException("user.not.found", key.substring(key.lastIndexOf(':') + 1));
        }
        UserDto value = json.readValue(cached, UserDto.class);
        if (settings.protection() == CacheSettings.Protection.SWR && isStale(key)) {
            stats.staleServed.incrementAndGet();
            report("STALE");
            refreshInBackground(key, database);
            return value;
        }
        stats.hits.incrementAndGet();
        log.debug("User profile cache HIT {}", key);
        report("HIT");
        return value;
    }

    private boolean isStale(String key) {
        Long remaining = redis.getExpire(key, TimeUnit.MILLISECONDS);
        return remaining != null && remaining >= 0 && remaining < Duration.ofSeconds(settings.staleWindowSeconds()).toMillis();
    }

    private UserDto loadAndStore(String key, Supplier<UserDto> database) {
        UserDto value;
        try {
            simulateCost();
            stats.dbLoads.incrementAndGet();
            value = database.get();
        } catch (UserNotFoundException missing) {
            storeNegative(key);
            throw missing;
        }
        try {
            redis.opsForValue().set(key, json.writeValueAsString(value), ttlForWrite());
            log.debug("User profile cache MISS {}", key);
            report("MISS");
        } catch (RuntimeException exception) {
            log.debug("User profile cache write failed, returning PostgreSQL result", exception);
            openCircuit();
            report("BYPASS");
        }
        return value;
    }

    private void storeNegative(String key) {
        if (settings.negativeTtlSeconds() <= 0) {
            return;
        }
        try {
            redis.opsForValue().set(key, MISSING, Duration.ofSeconds(settings.negativeTtlSeconds()));
            stats.negativeStored.incrementAndGet();
        } catch (RuntimeException exception) {
            openCircuit();
        }
    }

    private UserDto singleFlight(String key, Supplier<UserDto> database) {
        CompletableFuture<UserDto> mine = new CompletableFuture<>();
        CompletableFuture<UserDto> leader = inFlight.putIfAbsent(key, mine);
        if (leader == null) {
            try {
                UserDto value = loadAndStore(key, database);
                mine.complete(value);
                return value;
            } catch (RuntimeException failure) {
                mine.completeExceptionally(failure);
                throw failure;
            } finally {
                inFlight.remove(key, mine);
            }
        }
        stats.coalesced.incrementAndGet();
        try {
            UserDto value = leader.get(settings.lockWaitMs(), TimeUnit.MILLISECONDS);
            report("COALESCED");
            return value;
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(failure.getCause());
        } catch (TimeoutException timeout) {
            stats.lockTimeouts.incrementAndGet();
            return loadAndStore(key, database);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the cache leader", interrupted);
        }
    }

    private UserDto withDistributedLock(String key, Supplier<UserDto> database) {
        try {
            return lockedLoad(key, database);
        } catch (UserNotFoundException missing) {
            throw missing;
        } catch (RuntimeException redisFailure) {
            log.debug("Distributed lock failed, reading PostgreSQL directly", redisFailure);
            openCircuit();
            stats.bypass.incrementAndGet();
            report("BYPASS");
            return database.get();
        }
    }

    private UserDto lockedLoad(String key, Supplier<UserDto> database) {
        String lockKey = LOCK_PREFIX + key.substring(PREFIX.length());
        String token = UUID.randomUUID().toString();
        Boolean acquired = redis.opsForValue().setIfAbsent(lockKey, token, Duration.ofMillis(settings.lockTtlMs()));
        if (Boolean.TRUE.equals(acquired)) {
            stats.lockAcquired.incrementAndGet();
            try {
                String again = redis.opsForValue().get(key);
                if (again != null) {
                    return fromCache(key, again, database);
                }
                return loadAndStore(key, database);
            } finally {
                release(lockKey, token);
            }
        }
        stats.lockWaits.incrementAndGet();
        long deadline = System.nanoTime() + Duration.ofMillis(settings.lockWaitMs()).toNanos();
        while (System.nanoTime() < deadline) {
            sleep(25);
            String cached = redis.opsForValue().get(key);
            if (cached != null) {
                stats.coalesced.incrementAndGet();
                report("COALESCED");
                if (MISSING.equals(cached)) {
                    stats.negativeHits.incrementAndGet();
                    throw new UserNotFoundException("user.not.found", key.substring(key.lastIndexOf(':') + 1));
                }
                return json.readValue(cached, UserDto.class);
            }
        }
        stats.lockTimeouts.incrementAndGet();
        return loadAndStore(key, database);
    }

    private void refreshInBackground(String key, Supplier<UserDto> database) {
        refreshExecutor.execute(() -> {
            String lockKey = LOCK_PREFIX + key.substring(PREFIX.length());
            String token = UUID.randomUUID().toString();
            try {
                if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lockKey, token,
                        Duration.ofMillis(settings.lockTtlMs())))) {
                    try {
                        stats.refreshes.incrementAndGet();
                        loadAndStore(key, database);
                    } finally {
                        release(lockKey, token);
                    }
                }
            } catch (RuntimeException failure) {
                log.debug("Background refresh of {} failed: {}", key, failure.toString());
            }
        });
    }

    private void release(String lockKey, String token) {
        try {
            redis.execute(RELEASE_LOCK, List.of(lockKey), token);
        } catch (RuntimeException failure) {
            log.debug("Releasing {} failed, it expires by itself", lockKey);
        }
    }

    private void simulateCost() {
        if (settings.loaderDelayMs() > 0 && jdbc != null) {
            jdbc.execute("SELECT pg_sleep(" + settings.loaderDelayMs() / 1000.0 + ")");
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void openCircuit() {
        if (consecutiveFailures.incrementAndGet() >= Math.max(settings.breakerThreshold(), 1)) {
            bypassUntilNanos = System.nanoTime() + retryAfterNanos;
            consecutiveFailures.set(0);
        }
    }

    private void redisWorked() {
        consecutiveFailures.set(0);
    }

    public void evict(UUID id, String keycloakId) {
        if (!enabled) {
            return;
        }
        List<String> keys = keycloakId == null || keycloakId.isBlank()
                ? List.of(idKey(id))
                : List.of(idKey(id), keycloakKey(keycloakId));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    delete(keys);
                }
            });
        } else {
            delete(keys);
        }
    }

    public long flushAll() {
        java.util.Set<String> keys = redis.keys(PREFIX + "*");
        if (keys == null || keys.isEmpty()) {
            return 0;
        }
        Long deleted = redis.delete(keys);
        return deleted == null ? 0 : deleted;
    }

    private void delete(List<String> keys) {
        try {
            redis.delete(keys);
            log.info("User profile cache INVALIDATED {}", keys);
        } catch (RuntimeException exception) {
            log.warn("User profile cache invalidation failed for {}, entries expire within {}", keys, ttl);
        }
    }

    private Duration ttlForWrite() {
        long jitterMillis = settings.jitterPercent() <= 0
                ? 0
                : ThreadLocalRandom.current().nextLong(ttl.toMillis() * settings.jitterPercent() / 100 + 1);
        Duration value = ttl.plusMillis(jitterMillis);
        return settings.protection() == CacheSettings.Protection.SWR
                ? value.plusSeconds(settings.staleWindowSeconds())
                : value;
    }

    private static void report(String status) {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletResponse response = attributes.getResponse();
            if (response != null && !response.isCommitted()) {
                response.setHeader(HEADER, status);
            }
        }
    }
}
