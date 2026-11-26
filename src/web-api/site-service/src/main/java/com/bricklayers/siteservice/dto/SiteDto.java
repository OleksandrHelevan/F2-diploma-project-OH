package com.bricklayers.siteservice.dto;

import com.bricklayers.siteservice.domain.ConstructionSite;
import com.bricklayers.siteservice.domain.SiteStatus;

import java.time.LocalDateTime;
import java.util.UUID;

public record SiteDto(
        UUID id,
        String name,
        String address,
        SiteStatus status,
        UUID companyId,
        UUID foremanId,
        String foremanName,
        String foremanEmail,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static SiteDto from(ConstructionSite site) {
        return new SiteDto(site.getId(), site.getName(), site.getAddress(), site.getStatus(), site.getCompanyId(),
                site.getForemanId(), site.getForemanName(), site.getForemanEmail(), site.getCreatedAt(),
                site.getUpdatedAt());
    }
}
