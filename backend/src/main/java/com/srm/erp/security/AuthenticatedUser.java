package com.srm.erp.security;

import java.util.Set;
import java.util.UUID;

public record AuthenticatedUser(
        UUID userId,
        String email,
        String fullName,
        Set<RoleCode> roles,
        UUID supplierId,
        int tokenVersion
) {
    public boolean hasRole(RoleCode role) {
        return roles.contains(role);
    }

    public boolean hasAnyRole(RoleCode... allowed) {
        for (RoleCode role : allowed) {
            if (roles.contains(role)) {
                return true;
            }
        }
        return false;
    }

    public boolean isSupplierScopedOnly() {
        return roles.contains(RoleCode.SUPPLIER_USER)
                && !hasAnyRole(
                RoleCode.SUPER_ADMIN,
                RoleCode.SRM_ADMIN,
                RoleCode.SUPPLIER_VERIFIER,
                RoleCode.PROCUREMENT_BUYER,
                RoleCode.PROCUREMENT_APPROVER,
                RoleCode.AUDITOR
        );
    }

    public RoleCode primaryRole() {
        return roles.stream().findFirst().orElse(RoleCode.SUPPLIER_USER);
    }
}
