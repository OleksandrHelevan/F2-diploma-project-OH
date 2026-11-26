package com.bricklayers.siteservice.dto;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record ReassignForemanRequest(@NotNull UUID foremanId) {
}
