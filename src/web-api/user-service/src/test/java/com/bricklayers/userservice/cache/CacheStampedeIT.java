package com.bricklayers.userservice.cache;

import com.bricklayers.userservice.cache.CacheSettings.Protection;
import com.bricklayers.userservice.dto.UserDto;
import com.bricklayers.userservice.entity.Role;
import com.bricklayers.userservice.exception.UserNotFoundException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers(disabledWithoutDocker = true)
class CacheStampedeIT {

    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
            .withExposedPorts(6379);

    static LettuceConnectionFactory factory;
    static StringRedisTemplate redis;
    final JsonMapper json = JsonMapper.builder().build();
    final UUID userId = UUID.randomUUID();
    final UserDto profile = new UserDto(userId, "worker", "worker@bricklayers.local", "Ivan", "Builder",
            Role.BUILDER, UUID.randomUUID(), true, LocalDateTime.of(2026, 11, 3, 12, 0), null);
    final AtomicInteger loaderCalls = new AtomicInteger();

    @BeforeAll
    static void startRedis() {
        if (!org.testcontainers.DockerClientFactory.instance().isDockerAvailable()) {
            return;
        }
        REDIS.start();
        factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        redis.afterPropertiesSet();
    }

    @AfterAll
    static void stopRedis() {
        if (factory != null) {
            factory.destroy();
        }
        REDIS.stop();
    }

    @BeforeEach
    void flush() {
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        loaderCalls.set(0);
    }

    private UserProfileCache cache(Protection protection, int jitter, long negativeTtl, long lockWaitMs, long staleWindow, long ttl) {
        CacheSettings settings = new CacheSettings(true, ttl, protection, jitter, negativeTtl, 5000, lockWaitMs, staleWindow, 0, 1);
        return new UserProfileCache(redis, json, settings, new CacheStats(), null, Duration.ofSeconds(5));
    }

    private Supplier<UserDto> slowLoader(long millis) {
        return () -> {
            loaderCalls.incrementAndGet();
            try {
                Thread.sleep(millis);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return profile;
        };
    }

    private void stampede(UserProfileCache cache, int threads, Supplier<UserDto> loader) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<UserDto>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return cache.byId(userId, loader);
            }));
        }
        start.countDown();
        for (Future<UserDto> future : futures) {
            assertThat(future.get(20, TimeUnit.SECONDS)).isEqualTo(profile);
        }
        pool.shutdown();
    }

    @Test
    void withoutProtectionEveryConcurrentMissHitsTheDatabase() throws Exception {
        UserProfileCache unprotected = cache(Protection.NONE, 10, 0, 3000, 30, 300);

        stampede(unprotected, 50, slowLoader(300));

        assertThat(loaderCalls.get()).isGreaterThan(25);
    }

    @Test
    void singleFlightCollapsesTheStampedeIntoOneDatabaseRead() throws Exception {
        UserProfileCache protectedCache = cache(Protection.SINGLE_FLIGHT, 10, 0, 3000, 30, 300);

        stampede(protectedCache, 50, slowLoader(300));

        assertThat(loaderCalls.get()).isEqualTo(1);
        assertThat(protectedCache.stats().coalesced.get()).isGreaterThan(40);
    }

    @Test
    void distributedLockLetsOnlyOneCallerLoadAcrossInstances() throws Exception {
        UserProfileCache first = cache(Protection.LOCK, 10, 0, 5000, 30, 300);
        UserProfileCache second = cache(Protection.LOCK, 10, 0, 5000, 30, 300);
        ExecutorService pool = Executors.newFixedThreadPool(60);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<UserDto>> futures = new ArrayList<>();
        Supplier<UserDto> loader = slowLoader(400);
        for (int i = 0; i < 60; i++) {
            UserProfileCache instance = i % 2 == 0 ? first : second;
            futures.add(pool.submit(() -> {
                start.await();
                return instance.byId(userId, loader);
            }));
        }
        start.countDown();
        for (Future<UserDto> future : futures) {
            assertThat(future.get(20, TimeUnit.SECONDS)).isEqualTo(profile);
        }
        pool.shutdown();

        assertThat(loaderCalls.get()).isEqualTo(1);
        assertThat(first.stats().lockTimeouts.get() + second.stats().lockTimeouts.get()).isZero();
    }

    @Test
    void anAbandonedLockDoesNotDeadlockCallersTheyFallBackAfterTheWaitTimeout() {
        UserProfileCache cache = cache(Protection.LOCK, 10, 0, 300, 30, 300);
        redis.opsForValue().set(UserProfileCache.LOCK_PREFIX + "id:" + userId, "crashed-holder", Duration.ofMinutes(1));

        UserDto result = cache.byId(userId, slowLoader(10));

        assertThat(result).isEqualTo(profile);
        assertThat(cache.stats().lockTimeouts.get()).isEqualTo(1);
        assertThat(loaderCalls.get()).isEqualTo(1);
    }

    @Test
    void staleWhileRevalidateServesTheOldValueAndRefreshesOnce() {
        UserProfileCache swr = cache(Protection.SWR, 0, 0, 3000, 60, 100);
        swr.byId(userId, slowLoader(1));
        assertThat(loaderCalls.get()).isEqualTo(1);
        redis.expire(UserProfileCache.idKey(userId), Duration.ofSeconds(30));

        UserDto served = swr.byId(userId, slowLoader(200));
        for (int i = 0; i < 5; i++) {
            swr.byId(userId, slowLoader(200));
        }

        assertThat(served).isEqualTo(profile);
        assertThat(swr.stats().staleServed.get()).isGreaterThanOrEqualTo(1);
        await().atMost(5, TimeUnit.SECONDS).untilAsserted(() -> assertThat(loaderCalls.get()).isEqualTo(2));
        await().atMost(5, TimeUnit.SECONDS).untilAsserted(() ->
                assertThat(redis.getExpire(UserProfileCache.idKey(userId), TimeUnit.SECONDS)).isGreaterThan(100));
    }

    @Test
    void negativeCachingStopsRepeatedLookupsOfMissingUsers() {
        UserProfileCache cache = cache(Protection.SINGLE_FLIGHT, 10, 30, 3000, 30, 300);
        UUID missing = UUID.randomUUID();
        Supplier<UserDto> loader = () -> {
            loaderCalls.incrementAndGet();
            throw new UserNotFoundException("user.not.found", missing);
        };

        for (int i = 0; i < 20; i++) {
            try {
                cache.byId(missing, loader);
            } catch (UserNotFoundException expected) {
                assertThat(expected.getMessageKey()).isEqualTo("user.not.found");
            }
        }

        assertThat(loaderCalls.get()).isEqualTo(1);
        assertThat(cache.stats().negativeStored.get()).isEqualTo(1);
        assertThat(cache.stats().negativeHits.get()).isEqualTo(19);
        assertThat(redis.getExpire(UserProfileCache.idKey(missing), TimeUnit.SECONDS)).isBetween(1L, 30L);
    }

    @Test
    void withoutNegativeCachingEveryLookupOfAMissingUserHitsTheDatabase() {
        UserProfileCache cache = cache(Protection.NONE, 10, 0, 3000, 30, 300);
        UUID missing = UUID.randomUUID();
        Supplier<UserDto> loader = () -> {
            loaderCalls.incrementAndGet();
            throw new UserNotFoundException("user.not.found", missing);
        };

        for (int i = 0; i < 20; i++) {
            try {
                cache.byId(missing, loader);
            } catch (UserNotFoundException expected) {
                assertThat(expected).isNotNull();
            }
        }

        assertThat(loaderCalls.get()).isEqualTo(20);
    }

    @Test
    void ttlJitterSpreadsExpirationAndZeroJitterSynchronisesIt() {
        UserProfileCache jittered = cache(Protection.NONE, 20, 0, 3000, 30, 1000);
        UserProfileCache synchronised = cache(Protection.NONE, 0, 0, 3000, 30, 1000);
        Set<Long> jitteredTtls = new HashSet<>();
        Set<Long> plainTtls = new HashSet<>();

        for (int i = 0; i < 100; i++) {
            UUID id = UUID.randomUUID();
            jittered.byId(id, () -> profile);
            jitteredTtls.add(redis.getExpire(UserProfileCache.idKey(id), TimeUnit.SECONDS));
        }
        for (int i = 0; i < 100; i++) {
            UUID id = UUID.randomUUID();
            synchronised.byId(id, () -> profile);
            plainTtls.add(redis.getExpire(UserProfileCache.idKey(id), TimeUnit.SECONDS));
        }

        assertThat(jitteredTtls.size()).isGreaterThan(20);
        assertThat(jitteredTtls).allMatch(ttl -> ttl >= 990 && ttl <= 1200);
        assertThat(plainTtls.size()).isLessThanOrEqualTo(2);
    }
}
