package com.bricklayers.siteservice.domain;

import java.util.EnumSet;
import java.util.Set;

public enum SiteStatus {
    PLANNED, IN_PROGRESS, SUSPENDED, COMPLETED;

    public Set<SiteStatus> allowedNext() {
        return switch (this) {
            case PLANNED -> EnumSet.of(IN_PROGRESS);
            case IN_PROGRESS -> EnumSet.of(SUSPENDED, COMPLETED);
            case SUSPENDED -> EnumSet.of(IN_PROGRESS, COMPLETED);
            case COMPLETED -> EnumSet.noneOf(SiteStatus.class);
        };
    }

    public boolean canMoveTo(SiteStatus target) {
        return allowedNext().contains(target);
    }
}
  