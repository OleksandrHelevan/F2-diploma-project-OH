package com.bricklayers.siteservice.scheduling;

import com.bricklayers.siteservice.idempotency.IdempotencyStore;
import com.bricklayers.siteservice.sharding.ShardRegistry;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.LockAssert;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

/**
 * Lab 10, task 3: the @Scheduled job that must run on one replica at a time.
 * It removes Idempotency-Key records older than the TTL and writes an audit row to {@code scheduled_job_run}
 * with the replica that did it. Every replica fires the trigger; ShedLock lets only the lock holder run the body.
 * lockAtLeastFor keeps the lock a bit longer than the run, so a replica whose clock fires a moment later
 * does not repeat the same tick.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.idempotency.cleanup-enabled", havingValue = "true", matchIfMissing = true)
public class IdempotencyKeyCleanupJob {
    static final String JOB = "idempotency-key-cleanup";

    private final IdempotencyStore store;
    private final JdbcTemplate controlShard;
    private final Duration ttl;
    private final Duration simulatedWork;
    private final String instanceId;

    public IdempotencyKeyCleanupJob(IdempotencyStore store, ShardRegistry registry,
                                    @Value("${app.idempotency.ttl:24h}") Duration ttl,
                                    @Value("${app.idempotency.cleanup-work:2s}") Duration simulatedWork,
                                    @Value("${app.instance-id:local}") String instanceId) {
        this.store = store;
        this.controlShard = registry.jdbc(0);
        this.ttl = ttl;
        this.simulatedWork = simulatedWork;
        this.instanceId = instanceId == null || instanceId.isBlank() ? "local" : instanceId;
    }

    @Scheduled(initialDelayString = "${app.idempotency.cleanup-initial-delay:10s}",
            fixedDelayString = "${app.idempotency.cleanup-interval:20s}")
    @SchedulerLock(name = JOB,
            lockAtLeastFor = "${app.idempotency.cleanup-lock-at-least:15s}",
            lockAtMostFor = "${app.idempotency.cleanup-lock-at-most:2m}")
    public void purgeExpiredKeys() {
        LockAssert.assertLocked();
        Instant started = Instant.now();
        log.info("[{}] {} started (holds the ShedLock lock)", instanceId, JOB);
        int removed = store.deleteOlderThan(ttl);
        pause();
        Instant finished = Instant.now();
        controlShard.update("""
                INSERT INTO scheduled_job_run (job_name, instance_id, started_at, finished_at, affected_rows)
                VALUES (?, ?, ?, ?, ?)""", JOB, instanceId, Timestamp.from(started), Timestamp.from(finished), removed);
        log.info("[{}] {} finished: removed {} expired key(s) in {} ms", instanceId, JOB, removed,
                Duration.between(started, finished).toMillis());
    }

    /** A real cleanup takes time; a short pause makes overlapping runs visible if the lock did not work. */
    private void pause() {
        try {
            Thread.sleep(simulatedWork.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
