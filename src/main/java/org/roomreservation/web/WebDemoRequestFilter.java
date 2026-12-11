package org.roomreservation.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Profile("web-demo")
class WebDemoRequestFilter extends OncePerRequestFilter {
    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD");

    private final boolean requireLoopback;

    WebDemoRequestFilter(@Value("${RR_DEMO_REQUIRE_LOOPBACK:true}") boolean requireLoopback) {
        this.requireLoopback = requireLoopback;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getServletPath().startsWith("/api/demo/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ((requireLoopback && !InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress())
                || (!READ_METHODS.contains(request.getMethod())
                    && !"1".equals(request.getHeader("X-Demo-Request")))) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        response.setHeader("Cache-Control", "no-store");
        chain.doFilter(request, response);
    }
}
