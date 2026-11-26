package com.bricklayers.userservice.controller;

import com.bricklayers.userservice.cache.UserProfileCache;
import com.bricklayers.userservice.dto.UserDto;
import com.bricklayers.userservice.service.UserService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/admin/lab/cache")
@ConditionalOnProperty(name = "app.lab.endpoints", havingValue = "true")
@PreAuthorize("hasRole('SUPERADMIN')")
@SecurityRequirement(name = "keycloak", scopes = {"openid", "profile", "email"})
@RequiredArgsConstructor
public class CacheLabController {

    private final UserService userService;
    private final UserProfileCache cache;

    @GetMapping("/profile/{id}")
    public UserDto profile(@PathVariable UUID id) {
        return userService.getById(id);
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("settings", cache.settings());
        result.put("counters", cache.stats().snapshot());
        return result;
    }

    @DeleteMapping("/stats")
    public Map<String, String> resetStats() {
        cache.stats().reset();
        return Map.of("status", "reset");
    }

    @DeleteMapping
    public Map<String, Long> flush() {
        return Map.of("deleted", cache.flushAll());
    }
}
