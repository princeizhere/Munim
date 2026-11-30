package com.server.controller;

import com.server.dto.host.HostInfoResponse;
import com.server.model.Shop;
import com.server.security.ClientIp;
import com.server.security.FirmHost;
import com.server.security.FirmHostResolver;
import com.server.security.HostKind;
import com.server.security.JwtCookies;
import com.server.service.PublicRateLimiter;
import com.server.service.SubdomainLookup;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Which of the app's addresses the page is on: the base address (the marketing site and
 * the sign-in), the app, the admin console, a firm's own address, or nothing of ours. Public
 * (the app asks before anything renders) and never cached: it takes no name, it
 * classifies the host this request really came to. Also a firm's public face by
 * name, for the sign-in page.
 */
@RestController
@RequestMapping("/api/v1/public/host")
@RequiredArgsConstructor
public class PublicHostController {

    private static final int MAX_PER_MINUTE = 300;
    private static final int MAX_LABEL = 63;

    private final FirmHostResolver hostResolver;
    private final ClientIp clientIp;
    /** Its own, not the Contact form's: every page load brings a visitor's key here. */
    private final PublicRateLimiter rateLimiter = new PublicRateLimiter();

    /** Shared sign-in across firm web addresses (see JwtCookies); empty = host-only cookie. */
    @Value("${app.cookie.domain:}")
    private String cookieDomain;

    @GetMapping
    public ResponseEntity<?> host(HttpServletRequest request) {
        if (!allowed(request)) return tooMany();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(hostInfo(request));
    }

    /**
     * What {@link #host} answers (GET /auth/session answers it too). The firm's details come from
     * the host resolver's cache, which this request's host was just resolved with: usually no
     * database read at all.
     */
    public HostInfoResponse hostInfo(HttpServletRequest request) {
        FirmHost host = hostResolver.resolve(request);
        SubdomainLookup.Firm firm = hostResolver.firm(host);
        return HostInfoResponse.builder()
                .enabled(host.kind() != HostKind.OFF)
                .baseDomain(hostResolver.baseDomain())
                .kind(host.kind().name())
                .subdomain(host.isFirm() ? host.subdomain() : null)
                .firm(firm != null ? publicFace(firm) : null)
                .sharedSignIn(host.kind() != HostKind.OFF
                        && JwtCookies.domainApplies(FirmHostResolver.requestHost(request), cookieDomain))
                .build();
    }

    /**
     * A firm's public face by its web address name, so the sign-in page can say where the
     * person goes next ("You'll go to Giriraj Agency"). The same name and logo the firm's own
     * address answers with: only a reviewed firm, at its current name. Anything else (and
     * everything with web addresses off) is not found.
     */
    @GetMapping("/firms/{subdomain}")
    public ResponseEntity<?> firm(@PathVariable String subdomain, HttpServletRequest request) {
        if (!allowed(request)) return tooMany();
        HostInfoResponse.Firm face = null;
        if (hostResolver.enabled() && subdomain.length() <= MAX_LABEL && subdomain.matches("[A-Za-z0-9-]+")) {
            SubdomainLookup.Firm firm = hostResolver.firm(hostResolver.resolveName(subdomain + "." + hostResolver.baseDomain()));
            if (firm != null) face = publicFace(firm);
        }
        return face != null
                ? ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(face)
                : ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore())
                        .body(Map.of("error", "Not found"));
    }

    /**
     * One budget per visitor for both, and GET /auth/session (AuthController). Hashed: a key of fixed
     * length, whatever the address came from.
     */
    boolean allowed(HttpServletRequest request) {
        return rateLimiter.allow("host:" + ClientIp.hash(clientIp.of(request)), MAX_PER_MINUTE, 60_000);
    }

    static ResponseEntity<Map<String, String>> tooMany() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).cacheControl(CacheControl.noStore())
                .body(Map.of("error", "Too many requests"));
    }

    /**
     * The firm's name and logo, as current as the resolver's cache (a change to either clears it).
     * Only once it's been reviewed: a firm still waiting for approval never shows its name publicly.
     */
    private static HostInfoResponse.Firm publicFace(SubdomainLookup.Firm firm) {
        return firm.status() == Shop.Status.ACTIVE || firm.status() == Shop.Status.SUSPENDED
                ? new HostInfoResponse.Firm(firm.name(), firm.logoUrl())
                : null;
    }
}
