package com.server.service;

import com.server.dto.auth.LoginResponse;
import com.server.exception.BadRequestException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.SignInHandoff;
import com.server.model.User;
import com.server.repository.SignInHandoffRepository;
import com.server.repository.UserRepository;
import com.server.security.FirmHostResolver;
import com.server.security.HostKind;
import com.server.security.JwtCookies;
import com.server.security.Secrets;
import com.server.security.SessionRevocations;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Carries a sign-in from the base address to another of the app's addresses when the
 * session cookie can't be shared between them (no {@code app.cookie.domain}, as on
 * {@code *.localhost}): the base address, where everyone signs in and which has the
 * session, issues a one-time code for the other host, and that host exchanges it for a
 * session of its own.
 * <ul>
 *   <li>The code is 32 random bytes; only its SHA-256 is stored. It works once, only on
 *       the host it was made for, for {@link #VALID_FOR}.</li>
 *   <li>The new session keeps the issuing session's id, so signing out on either
 *       address ends both (SessionRevocations). A code made by a token from before a
 *       password change is refused, as that token is.</li>
 *   <li>Only a firm's address, the app's ({@code app.}: the firm chooser) and
 *       the admin console's take a code: they're the ones the app signs in from the base
 *       address. The base address itself and {@code www.} never redeem one.</li>
 *   <li>Being signed in on an address grants nothing by itself: firm access is still
 *       checked on every request, as with the shared cookie.</li>
 * </ul>
 * In production APP_COOKIE_DOMAIN shares the cookie and nothing is handed over. Without
 * it on a real domain the server doesn't start, unless that is meant
 * ({@code app.hosts.handoff-without-cookie-domain}); local and test domains don't need it.
 */
@Slf4j
@Service
public class SignInHandoffService {

    static final Duration VALID_FOR = Duration.ofSeconds(60);

    private static final String EXPIRED = "This sign-in link has expired. Sign in again.";
    private static final int MAX_HOST = 253;
    private static final Set<HostKind> TARGETS = EnumSet.of(HostKind.APP, HostKind.ADMIN, HostKind.FIRM);
    /** Base domains only a developer's machine or a test uses: hand-overs need no opt-in there. */
    private static final List<String> LOCAL_DOMAINS = List.of("localhost", "lvh.me");
    private static final List<String> LOCAL_SUFFIXES = List.of(".localhost", ".lvh.me", ".test", ".example",
            ".invalid", ".local");

    private final SignInHandoffRepository handoffRepository;
    private final UserRepository userRepository;
    private final AuthService authService;
    private final FirmHostResolver hostResolver;
    private final SessionRevocations revocations;
    /** The shared cookie domain (app.cookie.domain); empty = host-only cookies. */
    private final String cookieDomain;

    /**
     * @param withoutCookieDomain hand sign-ins over on a real base domain with no
     *                            APP_COOKIE_DOMAIN on purpose; otherwise that stops the start
     */
    public SignInHandoffService(SignInHandoffRepository handoffRepository, UserRepository userRepository,
                                AuthService authService, FirmHostResolver hostResolver,
                                SessionRevocations revocations,
                                @Value("${app.cookie.domain:}") String cookieDomain,
                                @Value("${app.hosts.handoff-without-cookie-domain:false}") boolean withoutCookieDomain) {
        this.handoffRepository = handoffRepository;
        this.userRepository = userRepository;
        this.authService = authService;
        this.hostResolver = hostResolver;
        this.revocations = revocations;
        this.cookieDomain = cookieDomain == null ? "" : cookieDomain.trim();
        if (hostResolver.enabled() && this.cookieDomain.isEmpty()) {
            String base = hostResolver.baseDomain();
            if (!withoutCookieDomain && !isLocalDomain(base)) {
                throw new IllegalStateException("APP_BASE_DOMAIN is " + base + " but APP_COOKIE_DOMAIN isn't set, so "
                        + "every address would need its own sign-in, handed over with one-time codes. Set "
                        + "APP_COOKIE_DOMAIN=" + base + " to share the sign-in (production), or "
                        + "APP_HANDOFF_WITHOUT_COOKIE_DOMAIN=true if handing it over is meant.");
            }
            log.warn("Sign-ins are handed over between addresses because APP_COOKIE_DOMAIN isn't set; "
                    + "set it to the base domain in production.");
        }
    }

    /** localhost, lvh.me, or a name under a top-level domain reserved for testing (RFC 2606, 6761, 6762). */
    static boolean isLocalDomain(String domain) {
        if (domain == null) return true;
        String d = domain.toLowerCase(Locale.ROOT);
        return LOCAL_DOMAINS.contains(d) || LOCAL_SUFFIXES.stream().anyMatch(d::endsWith);
    }

    /**
     * Whether a sign-in has to be handed over to {@code targetHost}: firm web addresses are
     * on, the shared cookie doesn't reach that host, and it's a firm's address, the app's or
     * the admin console's (the addresses that take a code).
     */
    public boolean needed(String targetHost) {
        if (!hostResolver.enabled() || targetHost == null || targetHost.isBlank()) return false;
        if (JwtCookies.domainApplies(targetHost, cookieDomain)) return false;
        String host = FirmHostResolver.cleanHost(targetHost);
        if (host.isEmpty() || host.length() > MAX_HOST) return false;
        return TARGETS.contains(hostResolver.resolveName(host).kind());
    }

    /**
     * A one-time code that signs this person in on {@code target} ({@code host[:port]}),
     * in session {@code sid}, for the token issued at {@code tokenIssuedAt} that asks
     * for it. Not found unless a hand-over to that host is {@link #needed}.
     */
    @Transactional
    public String issue(Long userId, String sid, Instant tokenIssuedAt, String target) {
        if (!needed(target)) throw new ResourceNotFoundException("Not found");
        Instant now = Instant.now();
        handoffRepository.deleteExpired(now);
        String code = Secrets.randomToken(32);
        handoffRepository.save(SignInHandoff.builder()
                .codeHash(Secrets.sha256Hex(code))
                .userId(userId)
                .sid(sid)
                .tokenIssuedAt(tokenIssuedAt)
                .host(FirmHostResolver.cleanHost(target))
                .expiresAt(now.plus(VALID_FOR))
                .build());
        return code;
    }

    /**
     * Uses a code on the host it was made for: the same checks as any sign-in, in the
     * issuing session. The profile is made for {@code requestedShopId} (the host's firm).
     * A code that is unknown, used, expired, for another host, whose session was signed
     * out since, or whose token was signed out by a password change since, is refused.
     */
    @Transactional
    public LoginResponse redeem(String code, String requestHost, Long requestedShopId) {
        SignInHandoff handoff = code == null || code.isBlank() ? null
                : handoffRepository.findByHashForUpdate(Secrets.sha256Hex(code)).orElse(null);
        Instant now = Instant.now();
        if (handoff == null || handoff.getUsedAt() != null || !handoff.getExpiresAt().isAfter(now)
                || requestHost == null || !handoff.getHost().equals(FirmHostResolver.cleanHost(requestHost))
                || revocations.isRevoked(handoff.getSid())) {
            throw new BadRequestException(EXPIRED);
        }
        handoff.setUsedAt(now);
        User user = userRepository.findById(handoff.getUserId())
                .orElseThrow(() -> new BadRequestException(EXPIRED));
        // Made by a token that a password change or reset has signed out since.
        Instant validFrom = user.getSessionsValidFrom();
        Instant madeBy = handoff.getTokenIssuedAt();
        if (validFrom != null && (madeBy == null || madeBy.isBefore(validFrom))) {
            throw new BadRequestException(EXPIRED);
        }
        return authService.issueLogin(user, requestedShopId, handoff.getSid());
    }
}
