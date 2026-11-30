package com.server.security;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import com.server.model.User;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Signs the request in and, on firm routes, decides which firm it works in. A token
 * whose session was ended by signing out ({@link SessionRevocations}), or issued before
 * the person's password was changed or reset, counts as none.
 * <p>
 * On a firm's own web address the host names the firm ({@link FirmHostResolver});
 * anywhere else the {@code X-Shop-Id} header does. Either way it must be one the
 * person owns or is a member of, and that can be opened ({@link AccessCache#isOpen}),
 * so the host only picks and never grants. A bad selection is refused — never swapped
 * for another firm. With no header (and no firm host), a person with exactly one open
 * firm gets that firm (old app versions, single-firm users); with two or more the
 * request is refused until a firm is chosen. See {@link RouteClass} for which paths are
 * firm routes.
 * <p>
 * With web addresses on, the admin API answers only on the admin host (or a host
 * outside the base domain, such as the load balancer's own name).
 */
@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    public static final String SHOP_HEADER = "X-Shop-Id";
    public static final String SHOP_USED_HEADER = "X-Shop-Id-Used";

    private static final String ADMIN_API = "/api/v1/admin";
    /** The session this filter signed the request in with (see {@link #currentSession}). */
    private static final String SESSION_ATTRIBUTE = JwtAuthFilter.class.getName() + ".session";

    private final JwtTokenProvider jwtTokenProvider;
    private final AccessCache accessCache;
    private final ObjectMapper objectMapper;
    private final FirmHostResolver hostResolver;

    /** Sessions ended by signing out. A field, so the filter can still be built by hand in tests. */
    @Autowired
    private SessionRevocations revocations;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        RouteClass routeClass = RouteClass.of(request);
        if (routeClass == RouteClass.PUBLIC) {
            // Every API answer says which firm it used, so the app can tell an older server apart.
            response.setHeader(SHOP_USED_HEADER, "none");
            filterChain.doFilter(request, response);
            return;
        }
        if (routeClass != RouteClass.OTHER) response.setHeader(SHOP_USED_HEADER, "none");

        // Defence in depth: a session that reaches a firm's, the app's or the base address can't
        // drive the admin console from there. Before any sign-in work, with a body the app
        // redirects on; the security rule on /api/v1/admin/** refuses the same requests.
        if (hostResolver.enabled() && isAdminApi(request) && !hostResolver.adminApiAllowed(request)) {
            refuse(response, new FirmRefused(HttpServletResponse.SC_FORBIDDEN, "ADMIN_HOST_ONLY",
                    "Open the admin console at admin." + hostResolver.baseDomain()));
            return;
        }

        // Parsed once: everything below uses this session, never the token again.
        JwtTokenProvider.Session session = currentSession(request);
        if (session == null) {
            filterChain.doFilter(request, response); // anonymous; the security rules answer 401
            return;
        }
        request.setAttribute(SESSION_ATTRIBUTE, session);

        Long userId = session.userId();
        AccessCache.UserAccess access = accessCache.get(userId);
        // A token from before a password change or reset is signed out, like a revoked one.
        if (access == null || !access.active() || !access.accepts(session.issuedAt())) {
            filterChain.doFilter(request, response);
            return;
        }

        List<SimpleGrantedAuthority> authorities = new ArrayList<>();
        if (access.isSuperAdmin()) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + User.Role.SUPER_ADMIN.name()));
            authorities.add(new SimpleGrantedAuthority(Permission.PLATFORM_ADMIN.name()));
        }
        boolean owner = access.ownsAnyFirm();
        if (accessCache.managesStaff(access, Instant.now())) {
            authorities.add(new SimpleGrantedAuthority(Permission.STAFF_MANAGE.name()));
        }

        Long shopId = null;
        User.Role role = null;
        if (routeClass == RouteClass.FIRM && !access.isSuperAdmin()) {
            Instant now = Instant.now();
            AccessCache.FirmAccess firm;
            try {
                firm = selectFirm(request, access, now);
            } catch (FirmRefused refused) {
                refuse(response, refused);
                return;
            }
            shopId = firm.shopId();
            role = firm.role();
            authorities.add(new SimpleGrantedAuthority(Permission.FIRM_MEMBER.name()));
            authorities.add(new SimpleGrantedAuthority("ROLE_" + role.name()));
            // The role's permissions, or an own role's ticked ones (CUSTOM).
            firm.permissionNames().forEach(p -> authorities.add(new SimpleGrantedAuthority(p)));
            response.setHeader(SHOP_USED_HEADER, String.valueOf(shopId));
        }

        UserPrincipal principal = new UserPrincipal(userId, shopId, role != null ? role.name() : null, owner);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, authorities));
        filterChain.doFilter(request, response);
    }

    private AccessCache.FirmAccess selectFirm(HttpServletRequest request, AccessCache.UserAccess access, Instant now) {
        String header = request.getHeader(SHOP_HEADER);
        FirmHost host = hostResolver.resolve(request);
        switch (host.kind()) {
            case FIRM -> {
                // A header naming another firm is a tab left over from another address: refuse
                // rather than act on a firm the page doesn't show.
                if (StringUtils.hasText(header) && !host.shopId().equals(parseId(header))) {
                    throw new FirmRefused(HttpServletResponse.SC_CONFLICT, "FIRM_HOST_MISMATCH",
                            "This page belongs to another firm. Reload to continue.");
                }
                return openFirm(access, host.shopId(), now);
            }
            case UNKNOWN -> throw new FirmRefused(HttpServletResponse.SC_NOT_FOUND, "FIRM_NOT_FOUND",
                    "No firm at this address");
            default -> {
                // Not a firm's address (or one host, as before): the header chooses, below.
            }
        }
        if (StringUtils.hasText(header)) {
            return openFirm(access, parseId(header), now);
        }
        List<AccessCache.FirmAccess> open = accessCache.openFirms(access, now);
        if (open.size() == 1) return open.get(0);
        if (open.isEmpty()) {
            throw new FirmRefused(HttpServletResponse.SC_FORBIDDEN, "NO_OPEN_FIRM",
                    "None of your firms can be opened right now");
        }
        throw new FirmRefused(HttpServletResponse.SC_CONFLICT, "FIRM_REQUIRED", "Choose a firm first");
    }

    /** The firm, if the person can reach it and open it right now; otherwise refused ({@code FIRM_ACCESS}). */
    private AccessCache.FirmAccess openFirm(AccessCache.UserAccess access, Long shopId, Instant now) {
        AccessCache.FirmAccess firm = shopId == null ? null : access.firm(shopId).orElse(null);
        if (firm == null || !accessCache.isOpen(firm, now)) {
            throw new FirmRefused(HttpServletResponse.SC_FORBIDDEN, "FIRM_ACCESS",
                    "You don't have access to this firm");
        }
        return firm;
    }

    /**
     * The firm a request asks for, for account routes that return firm details (sign-in,
     * the profile): the host's firm on a firm's own address, otherwise the
     * {@code X-Shop-Id} header. Null = none asked for. Not checked here: callers only
     * return details of a firm the person can open.
     */
    public Long requestedFirm(HttpServletRequest request) {
        FirmHost host = hostResolver.resolve(request);
        return host.isFirm() ? host.shopId() : parseId(request.getHeader(SHOP_HEADER));
    }

    /** On the decoded path the security rules match, so {@code /api/v1/%61dmin/...} counts too. */
    private static boolean isAdminApi(HttpServletRequest request) {
        String path = RouteClass.path(request);
        return path.equals(ADMIN_API) || path.startsWith(ADMIN_API + "/");
    }

    /** Parses a firm id; anything else (blank, text, zero, negative) is null. */
    public static Long parseId(String value) {
        if (value == null) return null;
        try {
            long id = Long.parseLong(value.trim());
            return id > 0 ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void refuse(HttpServletResponse response, FirmRefused refused) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", refused.status);
        body.put("error", refused.getMessage());
        // The same text as "message" too: some of the app's error toasts read that field.
        body.put("message", refused.getMessage());
        body.put("code", refused.code);
        response.setStatus(refused.status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), body);
    }

    /**
     * A request refused before it reaches a controller: a bad firm selection, a firm whose plan
     * has expired, an owner on hold, or the admin API on another host.
     */
    private static final class FirmRefused extends RuntimeException {
        final int status;
        final String code;

        FirmRefused(int status, String code, String message) {
            super(message, null, false, false);
            this.status = status;
            this.code = code;
        }
    }

    /**
     * The request's session token: valid, and its session not ended by signing out. Null =
     * signed out. Also what sign-out and the sign-in hand-over use, so they act on the
     * session this filter signs in.
     */
    public String currentToken(HttpServletRequest request) {
        JwtTokenProvider.Session session = currentSession(request);
        return session != null ? session.token() : null;
    }

    /**
     * As {@link #currentToken}, with what the token says (user, sid, expiry), parsed once.
     * When this filter already signed the request in, that same session, so a controller
     * never parses the token again (it could have expired since). Never throws for a bad
     * or expired token: that's just signed out.
     */
    public JwtTokenProvider.Session currentSession(HttpServletRequest request) {
        if (request.getAttribute(SESSION_ATTRIBUTE) instanceof JwtTokenProvider.Session signedIn) return signedIn;

        // 1. The newest valid jwt cookie: a browser can send two (see JwtCookies).
        List<String> values = new ArrayList<>();
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (JwtCookies.NAME.equals(cookie.getName())) values.add(cookie.getValue());
            }
        }
        JwtTokenProvider.Session session = JwtCookies.pick(values, jwtTokenProvider, revocations);
        if (session != null) return session;

        // 2. Fallback to Authorization header, when no cookie is valid
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return JwtCookies.pick(List.of(bearerToken.substring(7)), jwtTokenProvider, revocations);
        }
        return null;
    }
}
