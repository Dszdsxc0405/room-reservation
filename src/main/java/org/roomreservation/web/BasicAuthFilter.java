package org.roomreservation.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.roomreservation.platform.UserAccounts;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates every /api request with HTTP Basic against D's accounts. The user ID is placed in
 * a request attribute; controllers never read identity from the request body. Successful checks
 * are cached briefly by a digest of the header so the PBKDF2 cost is not paid on every call.
 */
final class BasicAuthFilter extends OncePerRequestFilter {
    static final String USER = "rr.authenticatedUser";
    private static final Duration CACHE_TTL = Duration.ofMinutes(2);

    private final UserAccounts accounts;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    BasicAuthFilter(UserAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        String user = header == null || !header.startsWith("Basic ") ? null : authenticate(header);
        if (user == null) {
            response.setHeader("WWW-Authenticate", "Basic realm=\"room-reservation\"");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json");
            response.getWriter().write("{\"code\":\"UNAUTHENTICATED\",\"message\":\"Sign in required\"}");
            return;
        }
        request.setAttribute(USER, user);
        chain.doFilter(request, response);
    }

    private String authenticate(String header) {
        String key = digest(header);
        var cached = cache.get(key);
        if (cached != null && cached.until().isAfter(Instant.now())) return cached.user();
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(header.substring(6).trim()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        int colon = decoded.indexOf(':');
        if (colon < 1) return null;
        var user = accounts.authenticate(decoded.substring(0, colon), decoded.substring(colon + 1));
        if (user.isEmpty()) {
            cache.remove(key);
            return null;
        }
        if (cache.size() > 10_000) cache.clear();
        cache.put(key, new Cached(user.get(), Instant.now().plus(CACHE_TTL)));
        return user.get();
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Cached(String user, Instant until) {}
}
