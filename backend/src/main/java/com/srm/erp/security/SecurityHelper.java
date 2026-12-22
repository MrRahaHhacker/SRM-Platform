package com.srm.erp.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

public final class SecurityHelper {

    private SecurityHelper() {}

    public static Optional<AuthenticatedUser> currentUserOptional() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthenticatedUser user) {
            return Optional.of(user);
        }
        return Optional.empty();
    }

    public static AuthenticatedUser requireCurrentUser() {
        return currentUserOptional()
                .orElseThrow(() -> new com.srm.erp.common.ApiException(
                        org.springframework.http.HttpStatus.UNAUTHORIZED,
                        "Authentication required"
                ));
    }
}
