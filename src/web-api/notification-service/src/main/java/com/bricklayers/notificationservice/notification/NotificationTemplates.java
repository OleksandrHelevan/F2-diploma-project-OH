package com.bricklayers.notificationservice.notification;

import com.bricklayers.common.notification.NotificationRequest;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class NotificationTemplates {

    public record Rendered(String subject, String body) {
    }

    public Rendered render(NotificationRequest request) {
        Map<String, String> params = request.params() == null ? Map.of() : request.params();
        return switch (request.type()) {
            case WELCOME -> new Rendered("Welcome to Bricklayers",
                    "Hello " + param(params, "displayName") + ",\n\nan account '" + param(params, "username")
                            + "' was created for you with the role " + param(params, "role") + ".\n");
            case ACCOUNT_CHANGED -> new Rendered("Your Bricklayers account was updated",
                    "Hello " + param(params, "displayName") + ",\n\nan administrator updated your account. "
                            + roleLine(params) + "\nAccount active: " + param(params, "active") + "\n");
            case SITE_REGISTERED -> new Rendered("New construction site: " + param(params, "siteName"),
                    "Hello " + param(params, "foremanName") + ",\n\nyou were assigned as foreman of the new site '"
                            + param(params, "siteName") + "' (" + param(params, "address") + ").\nStatus: "
                            + param(params, "status") + "\n");
            case SITE_STATUS_CHANGED -> new Rendered("Site status changed: " + param(params, "siteName"),
                    "Hello " + param(params, "foremanName") + ",\n\nthe status of the site '"
                            + param(params, "siteName") + "' changed from " + param(params, "previousStatus")
                            + " to " + param(params, "status") + ".\n");
            case FOREMAN_REASSIGNED -> new Rendered("You are now foreman of " + param(params, "siteName"),
                    "Hello " + param(params, "foremanName") + ",\n\nthe site '" + param(params, "siteName")
                            + "' (" + param(params, "address") + ") was handed over to you by "
                            + param(params, "previousForemanName") + ".\nStatus: " + param(params, "status") + "\n");
        };
    }

    private static String roleLine(Map<String, String> params) {
        String role = param(params, "role");
        String previousRole = params.get("previousRole");
        return previousRole == null || previousRole.equals(role)
                ? "Your role is " + role + "."
                : "Your role changed from " + previousRole + " to " + role + ".";
    }

    private static String param(Map<String, String> params, String key) {
        String value = params.get(key);
        return value == null || value.isBlank() ? "-" : value;
    }
}
