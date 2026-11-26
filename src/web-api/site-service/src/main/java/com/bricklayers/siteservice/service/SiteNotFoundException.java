package com.bricklayers.siteservice.service;

import java.util.UUID;

public class SiteNotFoundException extends RuntimeException {
    public SiteNotFoundException(UUID id) {
        super("Construction site " + id + " not found");
    }
}
