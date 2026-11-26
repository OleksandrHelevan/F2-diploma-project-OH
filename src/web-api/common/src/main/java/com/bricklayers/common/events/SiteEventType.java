package com.bricklayers.common.events;

public enum SiteEventType {
    SITE_REGISTERED("site.registered"),

    SITE_STATUS_CHANGED("site.status-changed"),

    FOREMAN_REASSIGNED("site.foreman-reassigned");

    private final String routingKey;

    SiteEventType(String routingKey) {
        this.routingKey = routingKey;
    }

    public String routingKey() {
        return routingKey;
    }
}
