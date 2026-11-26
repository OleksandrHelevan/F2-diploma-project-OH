package com.bricklayers.siteservice.service;

import com.bricklayers.siteservice.domain.SiteStatus;

public class InvalidStatusTransitionException extends RuntimeException {
    public InvalidStatusTransitionException(SiteStatus from, SiteStatus to) {
        super("A site cannot move from " + from + " to " + to + "; allowed: " + from.allowedNext());
    }
}
