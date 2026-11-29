package com.bricklayers.siteservice.idempotency;

import com.bricklayers.siteservice.sharding.ShardRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Lab 10, task 2: stored responses per (user, Idempotency-Key). Kept on the control shard (shard 0),
 * the same database that holds the ShedLock table.
 */
@Component
public class IdempotencyStore {
    static final String IN_PROGRESS = "IN_PROGRESS";
    static final String COMPLETED = "COMPLETED";

    public record Record(String requestHash, String state, Integer status, String contentType, String location,
                         String body) {
        boolean completed() {
            return COMPLETED.equals(state);
        }
    }

    private final JdbcTemplate jdbc;

    @Autowired
    public IdempotencyStore(ShardRegistry registry) {
        this(registry.jdbc(0));
    }

    IdempotencyStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Claims the key. True means "this request owns the key and must be processed". */
    public boolean tryStart(String userId, String key, String requestHash) {
        return jdbc.update("""
                INSERT INTO idempotency_record (user_id, idempotency_key, request_hash, state, created_at)
                VALUES (?, ?, ?, 'IN_PROGRESS', now())
                ON CONFLICT (user_id, idempotency_key) DO NOTHING""", userId, key, requestHash) == 1;
    }

    public Optional<Record> find(String userId, String key) {
        List<Record> rows = jdbc.query("""
                SELECT request_hash, state, response_status, response_content_type, response_location, response_body
                FROM idempotency_record WHERE user_id = ? AND idempotency_key = ?""",
                (rs, i) -> new Record(rs.getString(1), rs.getString(2), (Integer) rs.getObject(3), rs.getString(4),
                        rs.getString(5), rs.getString(6)),
                userId, key);
        return rows.stream().findFirst();
    }

    public void complete(String userId, String key, int status, String contentType, String location, String body) {
        jdbc.update("""
                UPDATE idempotency_record
                SET state = 'COMPLETED', response_status = ?, response_content_type = ?, response_location = ?,
                    response_body = ?, completed_at = now()
                WHERE user_id = ? AND idempotency_key = ?""", status, contentType, location, body, userId, key);
    }

    /** Forgets the key (5xx or exception): the client may retry with the same key. */
    public void release(String userId, String key) {
        jdbc.update("DELETE FROM idempotency_record WHERE user_id = ? AND idempotency_key = ? AND state = 'IN_PROGRESS'",
                userId, key);
    }

    /** An IN_PROGRESS row older than the timeout belongs to a crashed request; drop it so the key can be reused. */
    public boolean releaseIfStale(String userId, String key, Duration inProgressTimeout) {
        return jdbc.update("""
                DELETE FROM idempotency_record
                WHERE user_id = ? AND idempotency_key = ? AND state = 'IN_PROGRESS'
                  AND created_at < now() - (? * interval '1 second')""",
                userId, key, inProgressTimeout.toSeconds()) == 1;
    }

    /** Used by the scheduled cleanup job. */
    public int deleteOlderThan(Duration ttl) {
        return jdbc.update("DELETE FROM idempotency_record WHERE created_at < now() - (? * interval '1 second')",
                ttl.toSeconds());
    }
}
