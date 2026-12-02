package com.groupware.authz.model;

public record AuthzDecision(boolean allowed, String reasonCode, String message) {
    public static AuthzDecision allow(String reasonCode) {
        return new AuthzDecision(true, reasonCode, "Access granted");
    }
    public static AuthzDecision deny(String reasonCode, String message) {
        return new AuthzDecision(false, reasonCode, message);
    }
}
