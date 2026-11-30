package com.server.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UrlPathHelper;

import java.util.List;

/**
 * What a request path needs from the firm selection (the {@code X-Shop-Id} header).
 * <ul>
 *   <li>{@link #PUBLIC}: no sign-in; the header is ignored.</li>
 *   <li>{@link #ACCOUNT}: the signed-in person, not a firm (profile, password,
 *       own photo, People, platform admin); the header is ignored,
 *       except that {@code GET /auth/me} uses it to choose which firm's details
 *       to return.</li>
 *   <li>{@link #FIRM}: works inside one firm; the header must name a firm the
 *       person may open, or the request is refused. Every {@code /api/v1/**}
 *       path is a firm route unless listed here, so new endpoints default to the
 *       safe choice.</li>
 *   <li>{@link #OTHER}: not part of the REST API (voice socket, errors); the
 *       handler checks access itself.</li>
 * </ul>
 */
public enum RouteClass {
    PUBLIC, ACCOUNT, FIRM, OTHER;

    private static final String API = "/api/v1";

    private static final List<String> PUBLIC_PREFIXES = List.of(
            "/api/v1/public", "/api/v1/auth/set-password", "/swagger-ui", "/api-docs", "/swagger-ui.html");

    private static final List<String> PUBLIC_POSTS = List.of(
            "/api/v1/auth/login", "/api/v1/auth/logout", "/api/v1/auth/handoff/redeem");

    private static final List<String> ACCOUNT_PREFIXES = List.of(
            "/api/v1/auth", "/api/v1/media/avatar", "/api/v1/people", "/api/v1/admin");

    public static RouteClass of(HttpServletRequest request) {
        return of(request.getMethod(), path(request));
    }

    /**
     * The path the security rules and controllers match: decoded and normalized, so
     * {@code /api/v1/%61dmin} is {@code /api/v1/admin}. Never the raw request URI.
     */
    public static String path(HttpServletRequest request) {
        return UrlPathHelper.defaultInstance.getPathWithinApplication(request);
    }

    public static RouteClass of(String method, String path) {
        if ("POST".equalsIgnoreCase(method) && PUBLIC_POSTS.contains(path)) return PUBLIC;
        for (String p : PUBLIC_PREFIXES) if (under(path, p)) return PUBLIC;
        if (!under(path, API)) return OTHER;
        for (String p : ACCOUNT_PREFIXES) if (under(path, p)) return ACCOUNT;
        return FIRM;
    }

    private static boolean under(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }
}
