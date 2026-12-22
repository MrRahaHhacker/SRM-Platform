package com.srm.erp.security;

import com.srm.erp.domain.entity.UserEntity;
import com.srm.erp.domain.repository.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final UserRepository userRepository;

    public JwtAuthenticationFilter(JwtService jwtService, UserRepository userRepository) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring(7).trim();
            JwtService.ParsedClaims claims = jwtService.parseAndVerify(token);

            if (claims != null && SecurityContextHolder.getContext().getAuthentication() == null) {
                UserEntity user = userRepository.findWithRolesById(claims.userId()).orElse(null);

                // Live DB check guarantees instant revocation on logout, suspend, or role change
                if (user != null
                        && "ACTIVE".equals(user.getAccountStatus())
                        && user.getTokenVersion() == claims.tokenVersion()) {

                    Set<RoleCode> activeRoles = user.getRoles().stream()
                            .map(r -> RoleCode.valueOf(r.getRoleCode()))
                            .collect(Collectors.toUnmodifiableSet());

                    AuthenticatedUser principal = new AuthenticatedUser(
                            user.getUserId(),
                            user.getEmail(),
                            user.getFullName(),
                            activeRoles,
                            user.getSupplier() != null ? user.getSupplier().getSupplierId() : null,
                            user.getTokenVersion()
                    );

                    List<SimpleGrantedAuthority> authorities = activeRoles.stream()
                            .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                            .toList();

                    UsernamePasswordAuthenticationToken authToken =
                            new UsernamePasswordAuthenticationToken(principal, null, authorities);
                    SecurityContextHolder.getContext().setAuthentication(authToken);
                }
            }
        }
        filterChain.doFilter(request, response);
    }
}
