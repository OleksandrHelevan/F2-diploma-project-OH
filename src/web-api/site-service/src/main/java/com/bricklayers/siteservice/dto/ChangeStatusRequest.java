package com.bricklayers.siteservice.dto;

import com.bricklayers.siteservice.domain.SiteStatus;
import jakarta.validation.constraints.NotNull;

public record ChangeStatusRequest(@NotNull SiteStatus status) {
}
