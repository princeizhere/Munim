package com.server.controller;

import com.server.security.ClientIp;
import com.server.security.FirmHostResolver;
import com.server.security.HostKind;
import com.server.service.PublicRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.EnumSet;
import java.util.Set;

/**
 * Whether the edge may get an HTTPS certificate for a host name. With firm web addresses served by
 * Caddy, every name under the base domain gets its certificate the first time a browser asks for it
 * (on-demand TLS), and Caddy first asks here: {@code GET /api/v1/public/tls-allowed?domain=<name>},
 * where only a 2xx lets it go on to the certificate authority.
 * <p>
 * 200 for the app's own addresses (the base domain, {@code www.}, {@code app.}, {@code admin.}) and
 * every firm's web address; 404 for anything else: a made-up or reserved name, one more than a label
 * deep, a host outside the base domain, and everything while web addresses are off. So strangers
 * sending random names can't spend the certificate authority's limits on us.
 * <p>
 * Harmless in public: no body, and it tells no more than {@code GET /public/host} on that name
 * already does. Lookups go through the host resolver's cache, and each caller has a budget. The
 * interim edge doesn't route it from outside at all; Caddy calls the server on 127.0.0.1:8080.
 */
@RestController
@RequestMapping("/api/v1/public/tls-allowed")
@RequiredArgsConstructor
public class TlsAllowedController {

    /** The hosts the app serves under the base domain. API ({@code api.}) isn't one: nothing links there. */
    private static final Set<HostKind> SERVED = EnumSet.of(
            HostKind.APEX, HostKind.WWW, HostKind.APP, HostKind.ADMIN, HostKind.FIRM);
    /** The longest host name DNS allows. */
    private static final int MAX_NAME = 253;
    /**
     * Per caller. Caddy is one caller (127.0.0.1) and asks once per new name, then keeps the
     * certificate; a flood of random names only delays a new firm's first certificate a minute.
     */
    public static final int MAX_PER_MINUTE = 600;

    private final FirmHostResolver hostResolver;
    private final ClientIp clientIp;
    /** Its own: the host lookups' budget (PublicHostController) is per visitor. */
    private final PublicRateLimiter rateLimiter = new PublicRateLimiter();

    @GetMapping
    public ResponseEntity<Void> allowed(@RequestParam(required = false) String domain, HttpServletRequest request) {
        if (!rateLimiter.allow("tls:" + ClientIp.hash(clientIp.of(request)), MAX_PER_MINUTE, 60_000)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).cacheControl(CacheControl.noStore()).build();
        }
        boolean served = domain != null && !domain.isBlank() && domain.length() <= MAX_NAME
                && SERVED.contains(hostResolver.resolveName(domain).kind());
        return ResponseEntity.status(served ? HttpStatus.OK : HttpStatus.NOT_FOUND)
                .cacheControl(CacheControl.noStore()).build();
    }
}
