package com.bricklayers.siteservice.service;

public class ForemanRejectedException extends RuntimeException {
    public ForemanRejectedException(String message) {
        super(message);
    }
}
