package com.srm.erp.service;

import com.srm.erp.common.ApiException;
import com.srm.erp.domain.entity.RefreshTokenEntity;
import com.srm.erp.domain.entity.RoleEntity;
import com.srm.erp.domain.entity.UserEntity;
import com.srm.erp.domain.repository.RefreshTokenRepository;
import com.srm.erp.domain.repository.RoleRepository;
import com.srm.erp.domain.repository.UserRepository;
import com.srm.erp.security.AuthenticatedUser;
import com.srm.erp.security.JwtService;
import com.srm.erp.security.RoleCode;
import com.srm.erp.security.SecurityProperties;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class AuthService implements ApplicationRunner {

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final SecurityProperties props;
    private final AuditService auditService;
    private final SecureRandom secureRandom = new SecureRandom();

    public AuthService(
            UserRepository userRepository,
            RoleRepository roleRepository,
            RefreshTokenRepository refreshTokenRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            SecurityProperties props,
            AuditService auditService
    ) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.props = props;
        this.auditService = auditService;
    }

    /**
     * Optional env-driven initial Super Admin bootstrap (no hardcoded passwords in source code).
     */
    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (props.bootstrapAdminEmail() != null && !props.bootstrapAdminEmail().isBlank()
                && props.bootstrapAdminPassword() != null && props.bootstrapAdminPassword().length() >= 12
                && !userRepository.existsAnySuperAdmin()) {
            createSuperAdmin(props.bootstrapAdminEmail(), props.bootstrapAdminPassword(), props.bootstrapAdminName());
        }
    }

    @Transactional
    public UserEntity bootstrapFirstSuperAdmin(String email, String password, String fullName) {
        if (userRepository.existsAnySuperAdmin()) {
            throw new ApiException(HttpStatus.CONFLICT, "Initial Super Admin has already been configured.");
        }
        if (password == null || password.length() < 12) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Admin password must be at least 12 characters.");
        }
        UserEntity admin = createSuperAdmin(email, password, fullName);
        auditService.recordSimple(null, "AUTH_BOOTSTRAP_SUPER_ADMIN", "USER", admin.getUserId(), null, "SUCCESS", "Initial Super Admin claimed");
        return admin;
    }

    @Transactional
    public AuthTokenBundle login(String rawEmail, String password, String clientIp, String userAgent) {
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase();
        UserEntity user = userRepository.findByEmailIgnoreCase(email).orElse(null);

        if (user == null) {
            auditService.recordSimple(null, "AUTH_LOGIN_FAILED", "USER", null, null, "FAILURE", "Unknown email login attempt");
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password, or account is not active");
        }

        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(Instant.now())) {
            auditService.recordSimple(null, "AUTH_LOGIN_LOCKED", "USER", user.getUserId(), null, "DENIED", "Account temporarily locked");
            throw new ApiException(HttpStatus.LOCKED, "Account is temporarily locked due to repeated failed attempts. Try again later.");
        }

        if (!"ACTIVE".equals(user.getAccountStatus()) || !passwordEncoder.matches(password, user.getPasswordHash())) {
            int attempts = user.getFailedLoginAttempts() + 1;
            user.setFailedLoginAttempts(attempts);
            if (attempts >= props.maxFailedLogins()) {
                user.setLockedUntil(Instant.now().plusSeconds(props.lockoutMinutes() * 60L));
            }
            user.setUpdatedAt(Instant.now());
            userRepository.save(user);
            auditService.recordSimple(null, "AUTH_LOGIN_FAILED", "USER", user.getUserId(), null, "FAILURE", "Invalid password or inactive account");
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password, or account is not active");
        }

        Set<RoleCode> roles = user.getRoles().stream()
                .map(r -> RoleCode.valueOf(r.getRoleCode()))
                .collect(Collectors.toUnmodifiableSet());
        if (roles.isEmpty()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "No active role assigned to this account");
        }

        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setLastLoginAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        userRepository.save(user);

        AuthenticatedUser principal = new AuthenticatedUser(
                user.getUserId(),
                user.getEmail(),
                user.getFullName(),
                roles,
                user.getSupplier() != null ? user.getSupplier().getSupplierId() : null,
                user.getTokenVersion()
        );

        JwtService.IssuedToken accessToken = jwtService.issueAccessToken(principal);
        String rawRefreshToken = issueRefreshToken(user, UUID.randomUUID(), clientIp, userAgent);

        auditService.recordSimple(principal, "AUTH_LOGIN_SUCCESS", "USER", user.getUserId(), principal.supplierId(), "SUCCESS", null);
        return new AuthTokenBundle(accessToken.token(), rawRefreshToken, accessToken.expiresInSeconds(), principal);
    }

    @Transactional
    public AuthTokenBundle refresh(String rawRefreshToken, String clientIp, String userAgent) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Refresh token is required");
        }
        String hash = sha256Hex(rawRefreshToken);
        RefreshTokenEntity stored = refreshTokenRepository.findByTokenHash(hash)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Invalid refresh token"));

        if (stored.isRevoked()) {
            // Token reuse detected — revoke entire family immediately!
            refreshTokenRepository.revokeFamily(stored.getFamilyId(), Instant.now());
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Refresh token reuse detected. Please sign in again.");
        }
        if (stored.getExpiresAt().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Refresh token expired");
        }

        UserEntity user = userRepository.findWithRolesById(stored.getUser().getUserId())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Account not found"));
        if (!"ACTIVE".equals(user.getAccountStatus())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Account is not active");
        }

        // Rotate refresh token
        stored.setRevoked(true);
        stored.setRevokedAt(Instant.now());
        refreshTokenRepository.save(stored);

        Set<RoleCode> roles = user.getRoles().stream()
                .map(r -> RoleCode.valueOf(r.getRoleCode()))
                .collect(Collectors.toUnmodifiableSet());
        AuthenticatedUser principal = new AuthenticatedUser(
                user.getUserId(),
                user.getEmail(),
                user.getFullName(),
                roles,
                user.getSupplier() != null ? user.getSupplier().getSupplierId() : null,
                user.getTokenVersion()
        );

        JwtService.IssuedToken accessToken = jwtService.issueAccessToken(principal);
        String nextRefresh = issueRefreshToken(user, stored.getFamilyId(), clientIp, userAgent);
        return new AuthTokenBundle(accessToken.token(), nextRefresh, accessToken.expiresInSeconds(), principal);
    }

    @Transactional
    public void logout(AuthenticatedUser actor) {
        UserEntity user = userRepository.findById(actor.userId()).orElse(null);
        if (user != null) {
            // Incrementing tokenVersion immediately invalidates all issued access tokens
            user.setTokenVersion(user.getTokenVersion() + 1);
            user.setUpdatedAt(Instant.now());
            userRepository.save(user);
            refreshTokenRepository.revokeAllForUser(user.getUserId(), Instant.now());
        }
        auditService.recordSimple(actor, "AUTH_LOGOUT", "USER", actor.userId(), actor.supplierId(), "SUCCESS", null);
    }

    private UserEntity createSuperAdmin(String email, String password, String fullName) {
        RoleEntity superAdminRole = roleRepository.findById(RoleCode.SUPER_ADMIN.name())
                .orElseThrow(() -> new IllegalStateException("SUPER_ADMIN role missing from database"));
        UserEntity user = new UserEntity();
        user.setEmail(email.trim().toLowerCase());
        user.setFullName(fullName != null && !fullName.isBlank() ? fullName.trim() : "Platform Super Admin");
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setAccountStatus("ACTIVE");
        user.setRoles(Set.of(superAdminRole));
        return userRepository.save(user);
    }

    private String issueRefreshToken(UserEntity user, UUID familyId, String clientIp, String userAgent) {
        byte[] rawBytes = new byte[48];
        secureRandom.nextBytes(rawBytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(rawBytes);

        RefreshTokenEntity rt = new RefreshTokenEntity();
        rt.setUser(user);
        rt.setTokenHash(sha256Hex(rawToken));
        rt.setFamilyId(familyId);
        rt.setExpiresAt(Instant.now().plusSeconds(props.refreshTokenTtlSeconds()));
        rt.setCreatedIp(clientIp != null && clientIp.length() > 64 ? clientIp.substring(0, 64) : clientIp);
        rt.setUserAgent(userAgent != null && userAgent.length() > 255 ? userAgent.substring(0, 255) : userAgent);
        refreshTokenRepository.save(rt);
        return rawToken;
    }

    private String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public record AuthTokenBundle(
            String accessToken,
            String refreshToken,
            long expiresIn,
            AuthenticatedUser user
    ) {}
}
