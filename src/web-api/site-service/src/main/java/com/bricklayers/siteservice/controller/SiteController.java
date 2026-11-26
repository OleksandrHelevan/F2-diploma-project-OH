package com.bricklayers.siteservice.controller;

import com.bricklayers.siteservice.dto.ChangeStatusRequest;
import com.bricklayers.siteservice.dto.CreateSiteRequest;
import com.bricklayers.siteservice.dto.ReassignForemanRequest;
import com.bricklayers.siteservice.dto.SiteDto;
import com.bricklayers.siteservice.dto.SiteStatsDto;
import com.bricklayers.siteservice.service.SiteService;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/sites")
@SecurityRequirement(name = "keycloak", scopes = {"openid", "profile", "email"})
@RequiredArgsConstructor
public class SiteController {
    private static final String CAN_MANAGE = "hasAnyRole('FOREMAN','COMPANY','SUPERADMIN')";

    private final SiteService sites;

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public List<SiteDto> list(@RequestParam(required = false) UUID companyId,
                              @RequestParam(defaultValue = "50") int limit) {
        return sites.list(companyId, Math.min(Math.max(limit, 1), 500)).stream().map(SiteDto::from).toList();
    }

    @GetMapping("/stats")
    @PreAuthorize("isAuthenticated()")
    public SiteStatsDto stats() {
        return sites.stats();
    }

    @GetMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    public SiteDto get(@PathVariable UUID id) {
        return SiteDto.from(sites.get(id));
    }

    @PostMapping
    @PreAuthorize(CAN_MANAGE)
    public ResponseEntity<SiteDto> register(@Valid @RequestBody CreateSiteRequest request,
                                            @AuthenticationPrincipal Jwt jwt) {
        SiteDto created = SiteDto.from(sites.register(request, jwt.getTokenValue()));
        return ResponseEntity.created(URI.create("/api/v1/sites/" + created.id())).body(created);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize(CAN_MANAGE)
    public SiteDto changeStatus(@PathVariable UUID id, @Valid @RequestBody ChangeStatusRequest request) {
        return SiteDto.from(sites.changeStatus(id, request.status()));
    }

    @PostMapping("/{id}/foreman")
    @PreAuthorize(CAN_MANAGE)
    public SiteDto reassignForeman(@PathVariable UUID id, @Valid @RequestBody ReassignForemanRequest request,
                                   @AuthenticationPrincipal Jwt jwt) {
        return SiteDto.from(sites.reassignForeman(id, request.foremanId(), jwt.getTokenValue()));
    }
}
