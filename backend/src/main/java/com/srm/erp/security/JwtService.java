package com.srm.erp.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    private final SecretKey signingKey;
    private final SecurityProperties props;

    public JwtService(SecurityProperties props, Environment env) {
        this.props = props;
        String configured = props.jwtSecret();
        boolean isProd = Arrays.asList(env.getActiveProfiles()).contains("prod");

        if (configured != null && configured.getBytes(StandardCharsets.UTF_8).length >= 32) {
            this.signingKey = Keys.hmacShaKeyFor(configured.getBytes(StandardCharsets.UTF_8));
        } else if (isProd) {
            throw new IllegalStateException("SRM_JWT_SECRET must be configured with at least 32 bytes in production.");
        } else {
            byte[] ephemeral = new byte[48];
            new SecureRandom().nextBytes(ephemeral);
            this.signingKey = Keys.hmacShaKeyFor(ephemeral);
            log.warn("SRM_JWT_SECRET is unset or shorter than 32 bytes; generated an ephemeral in-memory dev signing key.");
        }
    }

    public IssuedToken issueAccessToken(AuthenticatedUser user) {
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(props.accessTokenTtlSeconds());
        List<String> roleNames = user.roles().stream().map(Enum::name).sorted().toList();

        var builder = Jwts.builder()
                .issuer(props.jwtIssuer())
                .subject(user.userId().toString())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiresAt))
                .claim("email", user.email())
                .claim("fullName", user.fullName())
                .claim("roles", roleNames)
                .claim("ver", user.tokenVersion());

        if (user.supplierId() != null) {
            builder.claim("supplierId", user.supplierId().toString());
        }

        return new IssuedToken(builder.signWith(signingKey).compact(), props.accessTokenTtlSeconds(), expiresAt);
    }

    public ParsedClaims parseAndVerify(String token) {
        try {
            Claims claims = Jwts.parser()
                    .requireIssuer(props.jwtIssuer())
                    .verifyWith(signingKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            UUID userId = UUID.fromString(claims.getSubject());
            String email = claims.get("email", String.class);
            String fullName = claims.get("fullName", String.class);
            Integer tokenVersion = claims.get("ver", Integer.class);
            String supplierIdRaw = claims.get("supplierId", String.class);
            UUID supplierId = (supplierIdRaw != null && !supplierIdRaw.isBlank()) ? UUID.fromString(supplierIdRaw) : null;

            @SuppressWarnings("unchecked")
            List<String> rawRoles = claims.get("roles", List.class);
            Set<RoleCode> roles = rawRoles == null ? Set.of() : rawRoles.stream()
                    .map(RoleCode::valueOf)
                    .collect(Collectors.toUnmodifiableSet());

            return new ParsedClaims(userId, email, fullName, roles, supplierId, tokenVersion != null ? tokenVersion : -1);
        } catch (JwtException | IllegalArgumentException ex) {
            return null;
        }
    }

    public record IssuedToken(String token, long expiresInSeconds, Instant expiresAt) {}

    public record ParsedClaims(
            UUID userId,
            String email,
            String fullName,
            Set<RoleCode> roles,
            UUID supplierId,
            int tokenVersion
    ) {}
}
