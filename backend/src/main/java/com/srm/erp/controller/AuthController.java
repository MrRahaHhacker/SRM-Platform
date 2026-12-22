package com.srm.erp.controller;

import com.srm.erp.common.ApiResponse;
import com.srm.erp.domain.entity.UserEntity;
import com.srm.erp.security.AuthenticatedUser;
import com.srm.erp.security.SecurityHelper;
import com.srm.erp.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of(
                "application", "SRM ERP API (Java Spring Boot + PostgreSQL)",
                "status", "UP",
                "timestamp", Instant.now().toString()
        );
    }

    @GetMapping("/auth/demo-accounts")
    public ApiResponse<List<Map<String, Object>>> demoAccounts() {
        // Never leak passwords or dummy accounts in production Java backend
        return ApiResponse.ok("Use /api/v1/auth/bootstrap-admin or corporate SSO/credentials to sign in", List.of());
    }

    @PostMapping("/auth/bootstrap-admin")
    public ResponseEntity<ApiResponse<Map<String, Object>>> bootstrapAdmin(@Valid @RequestBody BootstrapAdminRequest req) {
        UserEntity admin = authService.bootstrapFirstSuperAdmin(req.email(), req.password(), req.fullName());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(
                "Initial Super Admin account created",
                Map.of("userId", admin.getUserId(), "email", admin.getEmail(), "fullName", admin.getFullName())
        ));
    }

    @PostMapping("/auth/login")
    public ApiResponse<Map<String, Object>> login(@Valid @RequestBody LoginRequest req, HttpServletRequest httpReq) {
        AuthService.AuthTokenBundle bundle = authService.login(
                req.email(), req.password(), httpReq.getRemoteAddr(), httpReq.getHeader("User-Agent")
        );
        return ApiResponse.ok("Login successful", toTokenResponse(bundle));
    }

    @PostMapping("/auth/refresh")
    public ApiResponse<Map<String, Object>> refresh(@Valid @RequestBody RefreshRequest req, HttpServletRequest httpReq) {
        AuthService.AuthTokenBundle bundle = authService.refresh(
                req.refreshToken(), httpReq.getRemoteAddr(), httpReq.getHeader("User-Agent")
        );
        return ApiResponse.ok("Token refreshed", toTokenResponse(bundle));
    }

    @PostMapping("/auth/logout")
    public ApiResponse<Void> logout() {
        AuthenticatedUser actor = SecurityHelper.requireCurrentUser();
        authService.logout(actor);
        return ApiResponse.ok("Logged out", null);
    }

    @GetMapping("/auth/me")
    public ApiResponse<AuthenticatedUser> me() {
        return ApiResponse.ok("Current session retrieved", SecurityHelper.requireCurrentUser());
    }

    private Map<String, Object> toTokenResponse(AuthService.AuthTokenBundle bundle) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("accessToken", bundle.accessToken());
        data.put("refreshToken", bundle.refreshToken());
        data.put("tokenType", "Bearer");
        data.put("expiresIn", bundle.expiresIn());
        data.put("userId", bundle.user().userId());
        data.put("email", bundle.user().email());
        data.put("fullName", bundle.user().fullName());
        data.put("roles", bundle.user().roles());
        data.put("supplierId", bundle.user().supplierId());
        return data;
    }

    public record LoginRequest(
            @NotBlank @Email String email,
            @NotBlank String password
    ) {}

    public record RefreshRequest(@NotBlank String refreshToken) {}

    public record BootstrapAdminRequest(
            @NotBlank @Email String email,
            @NotBlank @Size(min = 12, max = 128) String password,
            @NotBlank @Size(max = 160) String fullName
    ) {}
}
