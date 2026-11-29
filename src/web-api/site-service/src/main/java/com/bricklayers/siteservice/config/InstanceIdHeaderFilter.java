package com.bricklayers.siteservice.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Tells which replica answered (useful when two site-service instances run behind the load balancer). */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class InstanceIdHeaderFilter extends OncePerRequestFilter {
    private final String instanceId;

    public InstanceIdHeaderFilter(@Value("${app.instance-id:}") String instanceId) {
        this.instanceId = instanceId;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!instanceId.isBlank()) {
            response.setHeader("X-Instance-ID", instanceId);
        }
        chain.doFilter(request, response);
    }
}
