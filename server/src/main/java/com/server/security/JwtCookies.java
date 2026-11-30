package com.server.security;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;

import java.util.List;
import java.util.Locale;

/**
 * The {@code jwt} session cookie.
 * <ul>
 *   <li>With {@code app.cookie.domain} set (production: the base domain), a sign-in on
 *       any host inside that domain gets {@code Domain=<it>}, so one sign-in works on
 *       every firm's address. Any host-only {@code jwt} left from before is cleared at
 *       the same time, so it can't shadow the shared one.</li>
 *   <li>Otherwise the cookie is host-only, as it always was.</li>
 *   <li>A browser can still send two {@code jwt} cookies (an old host-only one, or one
 *       planted with a longer Path): {@link #pickToken} uses the newest valid one whose
 *       session wasn't ended by signing out.</li>
 * </ul>
 */
public final class JwtCookies {

    public static final String NAME = "jwt";

    private JwtCookies() {}

    /**
     * One {@code Set-Cookie} value. SameSite isn't supported by the jakarta Cookie API,
     * so the header is built by hand. SameSite=None (app and API on unrelated domains) is
     * only accepted by browsers together with Secure, so it forces Secure.
     */
    public static String header(String value, long maxAgeSeconds, String sameSite, boolean secure, String domain) {
        String site = "none".equalsIgnoreCase(sameSite) ? "None"
                : "strict".equalsIgnoreCase(sameSite) ? "Strict" : "Lax";
        StringBuilder out = new StringBuilder(NAME).append('=').append(value == null ? "" : value)
                .append("; Path=/; HttpOnly; Max-Age=").append(maxAgeSeconds)
                .append("; SameSite=").append(site);
        if (secure || "None".equals(site)) out.append("; Secure");
        if (domain != null && !domain.isBlank()) out.append("; Domain=").append(domain.trim());
        return out.toString();
    }

    /** Whether the shared cookie domain covers this host: the domain itself or a host under it. */
    public static boolean domainApplies(String requestHost, String cookieDomain) {
        String domain = bareDomain(cookieDomain);
        String host = bareHost(requestHost);
        if (domain.isEmpty() || host.isEmpty()) return false;
        return host.equals(domain) || host.endsWith("." + domain);
    }

    /**
     * Sets the session cookie (or clears it, with an empty value and max-age 0). Every
     * cookie is added, never set, so the second one can't replace the first.
     */
    public static void write(HttpServletResponse res, String requestHost, String value, long maxAge,
                             String sameSite, boolean secure, String cookieDomain) {
        if (domainApplies(requestHost, cookieDomain)) {
            res.addHeader(HttpHeaders.SET_COOKIE, header(value, maxAge, sameSite, secure, bareDomain(cookieDomain)));
            res.addHeader(HttpHeaders.SET_COOKIE, header("", 0, sameSite, secure, null));
        } else {
            res.addHeader(HttpHeaders.SET_COOKIE, header(value, maxAge, sameSite, secure, null));
        }
    }

    /**
     * The valid token issued most recently (the first one on a tie), or null when none is
     * valid. So a fresh sign-in beats a stale cookie, whatever order the browser sends them in.
     */
    public static String pickToken(List<String> candidates, JwtTokenProvider tokens) {
        return pickToken(candidates, tokens, null);
    }

    /**
     * As {@link #pickToken(List, JwtTokenProvider)}, also skipping tokens whose session was
     * ended by signing out. A token is checked only when it would be chosen, so usually one
     * check per request. Null {@code revocations} = no check.
     */
    public static String pickToken(List<String> candidates, JwtTokenProvider tokens, SessionRevocations revocations) {
        JwtTokenProvider.Session picked = pick(candidates, tokens, revocations);
        return picked != null ? picked.token() : null;
    }

    /**
     * As {@link #pickToken(List, JwtTokenProvider, SessionRevocations)}, with what the chosen
     * token says. Each token is parsed once and its issue time, sid and user id all come
     * from that one parse, so a token expiring meanwhile can't fail a later read: it was
     * either valid when parsed or skipped.
     */
    public static JwtTokenProvider.Session pick(List<String> candidates, JwtTokenProvider tokens,
                                                SessionRevocations revocations) {
        if (candidates == null) return null;
        JwtTokenProvider.Session best = null;
        for (String token : candidates) {
            JwtTokenProvider.Session session = tokens.read(token);
            if (session == null) continue; // invalid or expired
            if (best == null || session.issuedAt().isAfter(best.issuedAt())) {
                if (revocations != null && revocations.isRevoked(session.sid())) continue; // signed out
                best = session;
            }
        }
        return best;
    }

    /** Lowercase, without {@code :port}. */
    private static String bareHost(String host) {
        if (host == null) return "";
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[")) return h; // an IPv6 address: never inside a cookie domain
        int colon = h.indexOf(':');
        return colon >= 0 ? h.substring(0, colon) : h;
    }

    /** As {@link #bareHost}, also without a leading dot ({@code .xyz.com} means {@code xyz.com}). */
    private static String bareDomain(String domain) {
        String d = bareHost(domain);
        while (d.startsWith(".")) d = d.substring(1);
        return d;
    }
}
