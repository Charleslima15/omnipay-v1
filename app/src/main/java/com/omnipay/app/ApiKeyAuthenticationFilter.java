package com.omnipay.app;

import com.omnipay.identity.Merchants;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Reads "Authorization: Bearer ..." and records who is calling. It never rejects a request itself:
 * the rules in {@link SecurityConfig} decide what an unidentified caller may do.
 */
class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private final Merchants merchants;
    private final byte[] adminToken;

    /** @param adminToken empty switches admin access off */
    ApiKeyAuthenticationFilter(Merchants merchants, String adminToken) {
        if (!adminToken.isEmpty() && adminToken.length() < 16) {
            throw new IllegalStateException("The admin token must be at least 16 characters");
        }
        this.merchants = merchants;
        this.adminToken = adminToken.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            String token = header.substring("Bearer ".length()).trim();
            if (isAdmin(token)) {
                identify("admin", "ROLE_ADMIN");
            } else {
                merchants.authenticate(token).ifPresent(id -> identify(id.toString(), "ROLE_MERCHANT"));
            }
        }
        chain.doFilter(request, response);
    }

    private boolean isAdmin(String token) {
        return adminToken.length > 0 && MessageDigest.isEqual(adminToken, token.getBytes(StandardCharsets.UTF_8));
    }

    private static void identify(String name, String role) {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                name, null, AuthorityUtils.createAuthorityList(role)));
        SecurityContextHolder.setContext(context);
    }
}
