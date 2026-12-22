package com.srm.erp.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "srm.security")
public record SecurityProperties(
        String jwtSecret,
        String jwtIssuer,
        long accessTokenTtlSeconds,
        long refreshTokenTtlSeconds,
        List<String> corsAllowedOrigins,
        int maxFailedLogins,
        int lockoutMinutes,
        int loginRateLimitPerMinute,
        String bootstrapAdminEmail,
        String bootstrapAdminPassword,
        String bootstrapAdminName
) {}
