package com.bricklayers.siteservice.idempotency;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Lab 10, task 2: Idempotency-Key for POST /api/v1/sites (registration of a construction site).
 * <ul>
 *   <li>no header: the request runs as usual;</li>
 *   <li>first request with a key: processed, the response (status, body, Location) is stored;</li>
 *   <li>the same key again: the stored response is replayed with {@code Idempotent-Replayed: true}, nothing is created;</li>
 *   <li>the key belongs to the authenticated user (JWT subject), so equal keys of two users are different requests;</li>
 *   <li>5xx responses and exceptions are not stored, the client may retry with the same key;</li>
 *   <li>the same key with another body: 422; the same key while the first request is still running: 409.</li>
 * </ul>
 * Runs after the Spring Security filter chain (default filter order), so the user is already authenticated.
 */
@Slf4j
@Component
public class IdempotencyFilter extends OncePerRequestFilter {
    public static final String HEADER = "Idempotency-Key";
    public static final String REPLAYED_HEADER = "Idempotent-Replayed";
    private static final int MAX_KEY_LENGTH = 255;

    private final IdempotencyStore store;
    private final List<String> paths;
    private final Duration inProgressTimeout;

    public IdempotencyFilter(IdempotencyStore store,
                             @Value("${app.idempotency.paths:/api/v1/sites}") List<String> paths,
                             @Value("${app.idempotency.in-progress-timeout:30s}") Duration inProgressTimeout) {
        this.store = store;
        this.paths = paths;
        this.inProgressTimeout = inProgressTimeout;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !paths.contains(request.getRequestURI())
                || request.getHeader(HEADER) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader(HEADER).trim();
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            chain.doFilter(request, response);
            return;
        }
        if (key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
            error(response, HttpStatus.BAD_REQUEST, HEADER + " must be 1.." + MAX_KEY_LENGTH + " characters");
            return;
        }
        String userId = auth.getName();
        CachedBodyRequest cached = new CachedBodyRequest(request);
        String hash = sha256(cached.body);

        if (!store.tryStart(userId, key, hash)) {
            Optional<IdempotencyStore.Record> existing = store.find(userId, key);
            if (existing.isEmpty() || (!existing.get().completed() && store.releaseIfStale(userId, key, inProgressTimeout))) {
                if (!store.tryStart(userId, key, hash)) {
                    error(response, HttpStatus.CONFLICT, "A request with this " + HEADER + " is being processed");
                    return;
                }
            } else {
                replayOrReject(existing.get(), hash, key, userId, response);
                return;
            }
        }

        ContentCachingResponseWrapper wrapper = new ContentCachingResponseWrapper(response);
        boolean stored = false;
        try {
            chain.doFilter(cached, wrapper);
            int status = wrapper.getStatus();
            if (status < 500) {
                store.complete(userId, key, status, wrapper.getContentType(), wrapper.getHeader(HttpHeaders.LOCATION),
                        new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8));
                stored = true;
                log.info("Idempotency-Key '{}' of user {}: response {} stored", key, userId, status);
            } else {
                log.info("Idempotency-Key '{}' of user {}: response {} not stored, the client may retry", key, userId, status);
            }
        } finally {
            if (!stored) {
                store.release(userId, key);
            }
            wrapper.copyBodyToResponse();
        }
    }

    private static void replayOrReject(IdempotencyStore.Record record, String hash, String key, String userId,
                                       HttpServletResponse response) throws IOException {
        if (!record.requestHash().equals(hash)) {
            error(response, HttpStatus.UNPROCESSABLE_CONTENT,
                    HEADER + " was already used with a different request body");
            return;
        }
        if (!record.completed()) {
            error(response, HttpStatus.CONFLICT, "A request with this " + HEADER + " is being processed");
            return;
        }
        log.info("Idempotency-Key '{}' of user {}: replaying stored response {}", key, userId, record.status());
        response.setStatus(record.status());
        response.setHeader(REPLAYED_HEADER, "true");
        if (record.contentType() != null) {
            response.setContentType(record.contentType());
        }
        if (record.location() != null) {
            response.setHeader(HttpHeaders.LOCATION, record.location());
        }
        if (record.body() != null) {
            byte[] body = record.body().getBytes(StandardCharsets.UTF_8);
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
        }
    }

    private static void error(HttpServletResponse response, HttpStatus status, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"status\":" + status.value() + ",\"error\":\"" + status.getReasonPhrase()
                + "\",\"message\":\"" + message.replace("\"", "'") + "\"}");
    }

    static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Reads the body once so it can be both hashed and passed on to the controller. */
    static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request) throws IOException {
            super(request);
            this.body = request.getInputStream().readAllBytes();
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return in.read(b, off, len);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }
    }
}
