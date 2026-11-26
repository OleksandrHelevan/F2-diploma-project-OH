package com.bricklayers.siteservice.client;

import java.util.UUID;

public record RemoteUser(
        UUID id,
        String username,
        String email,
        String firstName,
        String lastName,
        String role,
        UUID companyId,
        boolean active
) {
    public String displayName() {
        String full = ((firstName == null ? "" : firstName) + " " + (lastName == null ? "" : lastName)).trim();
        return full.isEmpty() ? username : full;
    }
}
