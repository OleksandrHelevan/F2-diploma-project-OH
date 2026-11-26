package com.bricklayers.siteservice.client;

import com.bricklayers.siteservice.client.feign.FeignUserLookup;
import com.bricklayers.siteservice.client.feign.UserFeignClient;
import com.bricklayers.siteservice.client.http.HttpInterfaceClientConfig;
import com.bricklayers.siteservice.client.http.HttpInterfaceUserLookup;
import com.bricklayers.siteservice.client.http.UserDirectoryHttpApi;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import feign.Request;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RestLookupsTest {
    private final UUID id = UUID.randomUUID();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private volatile int status = 200;
    private volatile long delayMs = 0;
    private HttpServer server;
    private HttpInterfaceUserLookup http;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/users/", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] body = ("{\"id\":\"" + id + "\",\"username\":\"ivan\",\"email\":\"ivan@example.com\","
                    + "\"firstName\":\"Ivan\",\"lastName\":\"Petrenko\",\"role\":\"FOREMAN\",\"active\":true,"
                    + "\"createdAt\":\"2026-11-01T10:00:00\",\"companyId\":null}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            if (status == 200) {
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } else {
                exchange.sendResponseHeaders(status, -1);
            }
            exchange.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        UserDirectoryHttpApi api = new HttpInterfaceClientConfig()
                .userDirectoryHttpApi(url, Duration.ofSeconds(1), Duration.ofSeconds(3));
        http = new HttpInterfaceUserLookup(api);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void httpInterface_readsTheUserAndForwardsTheToken() {
        RemoteUser user = http.find(id, "abc.def");

        assertThat(user.email()).isEqualTo("ivan@example.com");
        assertThat(user.displayName()).isEqualTo("Ivan Petrenko");
        assertThat(user.companyId()).isNull();
        assertThat(authorization.get()).isEqualTo("Bearer abc.def");
    }

    @Test
    void httpInterface_404IsUserNotFound() {
        status = 404;
        assertThatThrownBy(() -> http.find(id, "t")).isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void httpInterface_5xxAndForbiddenAreUnavailable() {
        status = 500;
        assertThatThrownBy(() -> http.find(id, "t")).isInstanceOf(UserDirectoryUnavailableException.class);
        status = 403;
        assertThatThrownBy(() -> http.find(id, "t")).isInstanceOf(UserDirectoryUnavailableException.class);
    }

    @Test
    void httpInterface_slowServerHitsTheReadTimeout() {
        delayMs = 6000;
        long started = System.nanoTime();

        assertThatThrownBy(() -> http.find(id, "t")).isInstanceOf(UserDirectoryUnavailableException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofMillis(5500));
    }

    @Test
    void httpInterface_refusedConnectionIsUnavailable() {
        server.stop(0);
        assertThatThrownBy(() -> http.find(id, "t")).isInstanceOf(UserDirectoryUnavailableException.class);
    }

    @Test
    void feign_mapsNotFoundAndEverythingElse() {
        UserFeignClient client = mock(UserFeignClient.class);
        FeignUserLookup feign = new FeignUserLookup(client);
        RemoteUser expected = new RemoteUser(id, "ivan", "ivan@example.com", "Ivan", null, "FOREMAN", null, true);
        when(client.getUser(id, "Bearer ok")).thenReturn(expected);
        when(client.getUser(id, "Bearer missing")).thenThrow(new FeignException.NotFound("nf", request(), null, null));
        when(client.getUser(id, "Bearer broken")).thenThrow(new FeignException.InternalServerError("boom", request(), null, null));

        assertThat(feign.find(id, "ok")).isEqualTo(expected);
        assertThatThrownBy(() -> feign.find(id, "missing")).isInstanceOf(UserNotFoundException.class);
        assertThatThrownBy(() -> feign.find(id, "broken")).isInstanceOf(UserDirectoryUnavailableException.class)
                .hasMessageContaining("Feign");
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.GET, "http://user-service/api/v1/users/x", Collections.emptyMap(), null,
                StandardCharsets.UTF_8, null);
    }
}
