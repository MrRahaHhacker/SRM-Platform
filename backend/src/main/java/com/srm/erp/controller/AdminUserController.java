package com.srm.erp.controller;

import com.srm.erp.common.ApiException;
import com.srm.erp.common.ApiResponse;
import com.srm.erp.domain.entity.RoleEntity;
import com.srm.erp.domain.entity.SupplierEntity;
import com.srm.erp.domain.entity.UserEntity;
import com.srm.erp.domain.repository.RefreshTokenRepository;
import com.srm.erp.domain.repository.RoleRepository;
import com.srm.erp.domain.repository.SupplierRepository;
import com.srm.erp.domain.repository.UserRepository;
import com.srm.erp.security.AuthenticatedUser;
import com.srm.erp.security.RoleCode;
import com.srm.erp.security.SecurityHelper;
import com.srm.erp.service.AuditService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/admin/users")
public class AdminUserController {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final SupplierRepository supplierRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;

    public AdminUserController(
            UserRepository userRepository,
            RoleRepository roleRepository,
            SupplierRepository supplierRepository,
            RefreshTokenRepository refreshTokenRepository,
            PasswordEncoder passwordEncoder,
            AuditService auditService
    ) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.supplierRepository = supplierRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','SRM_ADMIN','AUDITOR','SUPPLIER_USER')")
    @Transactional(readOnly = true)
    public ApiResponse<List<Map<String, Object>>> list() {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        List<UserEntity> users = actor.isSupplierScopedOnly()
                ? userRepository.findAllBySupplierId(actor.supplierId())
                : userRepository.findAllWithRoles();
        return ApiResponse.ok("Users retrieved successfully", users.stream().map(this::toDto).toList());
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','SRM_ADMIN','SUPPLIER_USER')")
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> create(@RequestBody Map<String, Object> body) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        boolean supplierOnly = actor.isSupplierScopedOnly();

        String fullName = str(body.get("fullName"));
        String email = str(body.get("email"));
        String password = str(body.get("password"));
        if (fullName == null || email == null || password == null || password.length() < 8) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Full name, valid email, and password (8+ chars) are required");
        }
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new ApiException(HttpStatus.CONFLICT, "A user with this email already exists");
        }

        Set<RoleCode> requestedRoles = supplierOnly ? Set.of(RoleCode.SUPPLIER_USER) : parseRoles(body.get("roles"));
        if (requestedRoles.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "At least one role is required");
        }
        // Privilege escalation guard
        if (requestedRoles.contains(RoleCode.SUPER_ADMIN) && !actor.hasRole(RoleCode.SUPER_ADMIN)) {
            auditService.recordSimple(actor, "USER_PRIVILEGE_ESCALATION_DENIED", "USER", null, null, "DENIED", "Non-SUPER_ADMIN tried to assign SUPER_ADMIN");
            throw new ApiException(HttpStatus.FORBIDDEN, "Only SUPER_ADMIN may assign SUPER_ADMIN role");
        }

        SupplierEntity supplier = resolveSupplier(actor, supplierOnly, requestedRoles, str(body.get("supplierId")));
        Set<RoleEntity> roleEntities = loadRoles(requestedRoles);

        UserEntity u = new UserEntity();
        u.setFullName(fullName);
        u.setEmail(email.toLowerCase());
        u.setPasswordHash(passwordEncoder.encode(password));
        u.setAccountStatus("PENDING".equals(upper(body.get("accountStatus"))) ? "PENDING" : "ACTIVE");
        u.setRoles(roleEntities);
        u.setSupplier(supplier);
        u = userRepository.save(u);

        auditService.recordSimple(actor, "USER_CREATED", "USER", u.getUserId(), supplier != null ? supplier.getSupplierId() : null, "SUCCESS", requestedRoles.toString());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok("User account created", toDto(u)));
    }

    @PatchMapping("/{userId}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','SRM_ADMIN','SUPPLIER_USER')")
    @Transactional
    public ApiResponse<Map<String, Object>> update(@PathVariable UUID userId, @RequestBody Map<String, Object> body) {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        boolean supplierOnly = actor.isSupplierScopedOnly();

        UserEntity target = userRepository.findWithRolesById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "User not found"));

        if (supplierOnly && (target.getSupplier() == null || !target.getSupplier().getSupplierId().equals(actor.supplierId()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only manage colleagues inside your own supplier organization");
        }

        boolean targetIsSuperAdmin = target.getRoles().stream().anyMatch(r -> "SUPER_ADMIN".equals(r.getRoleCode()));
        if (targetIsSuperAdmin && !actor.hasRole(RoleCode.SUPER_ADMIN)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only SUPER_ADMIN can modify a SUPER_ADMIN account");
        }

        String fullName = str(body.get("fullName"));
        if (fullName != null) target.setFullName(fullName);

        String status = upper(body.get("accountStatus"));
        boolean revokedSession = false;
        if (status != null) {
            if (!Set.of("PENDING", "ACTIVE", "SUSPENDED", "DISABLED").contains(status)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid account status");
            }
            if (!status.equals(target.getAccountStatus()) && Set.of("SUSPENDED", "DISABLED").contains(status)) {
                revokedSession = true;
            }
            target.setAccountStatus(status);
        }

        if (!supplierOnly && body.containsKey("roles")) {
            Set<RoleCode> newRoles = parseRoles(body.get("roles"));
            if (newRoles.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "At least one role is required");
            if (newRoles.contains(RoleCode.SUPER_ADMIN) && !actor.hasRole(RoleCode.SUPER_ADMIN)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Only SUPER_ADMIN may assign SUPER_ADMIN role");
            }
            target.setRoles(loadRoles(newRoles));
            target.setSupplier(resolveSupplier(actor, false, newRoles, str(body.get("supplierId"))));
            revokedSession = true;
        }

        String newPassword = str(body.get("password"));
        if (newPassword != null) {
            if (newPassword.length() < 8) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Password must be at least 8 characters");
            }
            target.setPasswordHash(passwordEncoder.encode(newPassword));
            revokedSession = true;
        }

        if (revokedSession) {
            // Immediately invalidate all live access & refresh tokens!
            target.setTokenVersion(target.getTokenVersion() + 1);
            refreshTokenRepository.revokeAllForUser(target.getUserId(), Instant.now());
        }

        target.setUpdatedAt(Instant.now());
        target = userRepository.save(target);

        auditService.recordSimple(actor, "USER_UPDATED", "USER", target.getUserId(), target.getSupplier() != null ? target.getSupplier().getSupplierId() : null, "SUCCESS", target.getAccountStatus());
        return ApiResponse.ok("User account updated", toDto(target));
    }

    private SupplierEntity resolveSupplier(AuthenticatedUser actor, boolean supplierOnly, Set<RoleCode> roles, String rawSupplierId) {
        if (supplierOnly) {
            return supplierRepository.findById(actor.supplierId())
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Linked supplier organization not found"));
        }
        if (roles.contains(RoleCode.SUPPLIER_USER)) {
            if (rawSupplierId == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "supplierId is required for SUPPLIER_USER role");
            }
            return supplierRepository.findById(UUID.fromString(rawSupplierId))
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Supplier organization not found"));
        }
        return null;
    }

    private Set<RoleCode> parseRoles(Object raw) {
        if (!(raw instanceof List<?> list)) return Set.of();
        return list.stream()
                .map(Object::toString)
                .map(String::trim)
                .map(String::toUpperCase)
                .map(RoleCode::valueOf)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Set<RoleEntity> loadRoles(Set<RoleCode> codes) {
        Set<RoleEntity> result = new HashSet<>();
        for (RoleCode code : codes) {
            RoleEntity entity = roleRepository.findById(code.name())
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Unknown role: " + code));
            result.add(entity);
        }
        return result;
    }

    private Map<String, Object> toDto(UserEntity u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", u.getUserId());
        m.put("email", u.getEmail());
        m.put("fullName", u.getFullName());
        m.put("accountStatus", u.getAccountStatus());
        m.put("roles", u.getRoles().stream().map(RoleEntity::getRoleCode).sorted().toList());
        m.put("supplierId", u.getSupplier() != null ? u.getSupplier().getSupplierId() : null);
        m.put("supplierName", u.getSupplier() != null ? u.getSupplier().getLegalName() : null);
        m.put("supplierNumber", u.getSupplier() != null ? u.getSupplier().getSupplierNumber() : null);
        m.put("createdAt", u.getCreatedAt());
        m.put("updatedAt", u.getUpdatedAt());
        return m;
    }

    private String str(Object val) {
        if (!(val instanceof String s)) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private String upper(Object val) {
        String s = str(val);
        return s != null ? s.toUpperCase() : null;
    }
}
