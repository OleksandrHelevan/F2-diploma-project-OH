package com.bricklayers.siteservice.idempotency;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class IdempotencyFilterTest {

    /** In-memory twin of the SQL store, same contract. */
    static class MemoryStore extends IdempotencyStore {
        final Map<String, Record> rows = new ConcurrentHashMap<>();

        MemoryStore() {
            super((JdbcTemplate) null);
        }

        private static String id(String user, String key) {
            return user + "|" + key;
        }

        @Override
        public boolean tryStart(String userId, String key, String requestHash) {
            return rows.putIfAbsent(id(userId, key), new Record(requestHash, IN_PROGRESS, null, null, null, null)) == null;
        }

        @Override
        public Optional<Record> find(String userId, String key) {
            return Optional.ofNullable(rows.get(id(userId, key)));
        }

        @Override
        public void complete(String userId, String key, int status, String contentType, String location, String body) {
            rows.computeIfPresent(id(userId, key),
                    (k, r) -> new Record(r.requestHash(), COMPLETED, status, contentType, location, body));
        }

        @Override
        public void release(String userId, String key) {
            rows.computeIfPresent(id(userId, key), (k, r) -> r.completed() ? r : null);
        }

        @Override
        public boolean releaseIfStale(String userId, String key, Duration timeout) {
            return false;
        }
    }

    /** Stand-in for SiteController: every successful call "creates" one site. */
    @RestController
    static class CreateController {
        final AtomicInteger created = new AtomicInteger();
        volatile HttpStatus failWith;

        @PostMapping("/api/v1/sites")
        ResponseEntity<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
            if (failWith != null) {
                return ResponseEntity.status(failWith).body(Map.of("message", "boom"));
            }
            int n = created.incrementAndGet();
            return ResponseEntity.created(URI.create("/api/v1/sites/" + n)).body(Map.of("id", n, "name", body.get("name")));
        }
    }

    private final MemoryStore store = new MemoryStore();
    private final CreateController controller = new CreateController();
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
            .addFilters(new IdempotencyFilter(store, List.of("/api/v1/sites"), Duration.ofSeconds(30)))
            .build();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private MvcResult send(String user, String key, String body) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(user, null, "ROLE_FOREMAN"));
        var request = post("/api/v1/sites").contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header(IdempotencyFilter.HEADER, key);
        }
        return mvc.perform(request).andReturn();
    }

    @Test
    void sameKeyReplaysTheStoredResponseAndCreatesOnce() throws Exception {
        MvcResult first = send("alice", "k-1", "{\"name\":\"Block A\"}");
        MvcResult second = send("alice", "k-1", "{\"name\":\"Block A\"}");

        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(second.getResponse().getStatus()).isEqualTo(201);
        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        assertThat(second.getResponse().getHeader("Location")).isEqualTo("/api/v1/sites/1");
        assertThat(second.getResponse().getHeader(IdempotencyFilter.REPLAYED_HEADER)).isEqualTo("true");
        assertThat(first.getResponse().getHeader(IdempotencyFilter.REPLAYED_HEADER)).isNull();
        assertThat(controller.created).hasValue(1);
    }

    @Test
    void keyBelongsToTheUser() throws Exception {
        send("alice", "same", "{\"name\":\"A\"}");
        MvcResult bob = send("bob", "same", "{\"name\":\"A\"}");

        assertThat(bob.getResponse().getHeader(IdempotencyFilter.REPLAYED_HEADER)).isNull();
        assertThat(controller.created).hasValue(2);
    }

    @Test
    void withoutHeaderEveryRequestCreates() throws Exception {
        send("alice", null, "{\"name\":\"A\"}");
        send("alice", null, "{\"name\":\"A\"}");

        assertThat(controller.created).hasValue(2);
        assertThat(store.rows).isEmpty();
    }

    @Test
    void serverErrorIsNotStoredSoTheClientCanRetry() throws Exception {
        controller.failWith = HttpStatus.SERVICE_UNAVAILABLE;
        assertThat(send("alice", "k-503", "{\"name\":\"A\"}").getResponse().getStatus()).isEqualTo(503);
        assertThat(store.rows).isEmpty();

        controller.failWith = null;
        MvcResult retry = send("alice", "k-503", "{\"name\":\"A\"}");
        assertThat(retry.getResponse().getStatus()).isEqualTo(201);
        assertThat(retry.getResponse().getHeader(IdempotencyFilter.REPLAYED_HEADER)).isNull();
        assertThat(controller.created).hasValue(1);
    }

    @Test
    void clientErrorIsStoredAndReplayed() throws Exception {
        controller.failWith = HttpStatus.UNPROCESSABLE_CONTENT;
        send("alice", "k-422", "{\"name\":\"A\"}");
        controller.failWith = null;
        MvcResult again = send("alice", "k-422", "{\"name\":\"A\"}");

        assertThat(again.getResponse().getStatus()).isEqualTo(422);
        assertThat(again.getResponse().getHeader(IdempotencyFilter.REPLAYED_HEADER)).isEqualTo("true");
        assertThat(controller.created).hasValue(0);
    }

    @Test
    void sameKeyWithAnotherBodyIsRejected() throws Exception {
        send("alice", "k-2", "{\"name\":\"A\"}");
        MvcResult other = send("alice", "k-2", "{\"name\":\"B\"}");

        assertThat(other.getResponse().getStatus()).isEqualTo(422);
        assertThat(controller.created).hasValue(1);
    }

    @Test
    void sameKeyWhileTheFirstRequestRunsIsAConflict() throws Exception {
        store.tryStart("alice", "k-busy", IdempotencyFilter.sha256("{\"name\":\"A\"}".getBytes()));
        MvcResult busy = send("alice", "k-busy", "{\"name\":\"A\"}");

        assertThat(busy.getResponse().getStatus()).isEqualTo(409);
        assertThat(controller.created).hasValue(0);
    }
}
