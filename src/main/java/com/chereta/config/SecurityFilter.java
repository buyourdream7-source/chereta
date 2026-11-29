package com.chereta.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** Security headers on every response, CSRF header on API writes, request size cap. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class SecurityFilter extends OncePerRequestFilter {
    private static final long MAX_BODY = 3L * 1024 * 1024;
    private static final String CSP = "default-src 'self'; img-src 'self' data: blob:; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; "
            + "font-src https://fonts.gstatic.com; script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'";

    private final boolean secure;

    public SecurityFilter(@Value("${chereta.cookie-secure:0}") String secure) {
        this.secure = "1".equals(secure) || "true".equalsIgnoreCase(secure);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Referrer-Policy", "same-origin");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        res.setHeader("Content-Security-Policy", CSP);
        if (secure) res.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");

        String path = req.getRequestURI();
        String method = req.getMethod();
        boolean read = "GET".equals(method) || "HEAD".equals(method);
        boolean api = path.startsWith("/api/");
        if (api && !path.startsWith("/api/logo/") && !path.startsWith("/api/photo/")) res.setHeader("Cache-Control", "no-store");

        if (!api) {
            if (!read) { error(res, 405, "method"); return; }
        } else if (!read) {
            if (!"chereta".equals(req.getHeader("X-Requested-With"))) { error(res, 403, "csrf"); return; }
            if (req.getContentLengthLong() > MAX_BODY) { error(res, 413, "too_large"); return; }
        }
        chain.doFilter(req, res);
    }

    private static void error(HttpServletResponse res, int status, String code) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json;charset=UTF-8");
        res.setHeader("Cache-Control", "no-store");
        res.getWriter().write("{\"error\":\"" + code + "\"}");
    }
}
