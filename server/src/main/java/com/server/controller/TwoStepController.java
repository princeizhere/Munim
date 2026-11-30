package com.server.controller;

import com.server.dto.auth.TwoStepCodeRequest;
import com.server.security.FirmHostResolver;
import com.server.security.JwtAuthFilter;
import com.server.security.JwtCookies;
import com.server.security.JwtTokenProvider;
import com.server.security.UserPrincipal;
import com.server.service.AuthService;
import com.server.service.PublicRateLimiter;
import com.server.service.TwoStepService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * The admin console's "Two-step sign-in" card (TwoStepService): how it stands, setting it up (a new
 * secret, then the app's first code turns it on and answers the recovery codes) and giving a code again
 * for an action that needs a recent one. The Munim admin only ({@code /api/v1/admin/**}: PLATFORM_ADMIN,
 * on the admin console's address). Nothing here turns it off: that's the break-glass (docs/DEPLOY.md).
 */
@RestController
@RequestMapping("/api/v1/admin/two-step")
@RequiredArgsConstructor
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
public class TwoStepController {

    /** Wrong codes before the account's code checks here are locked for {@link #LOCK_MS}, as wrong passwords are. */
    private static final int WRONG_CODES = 5;
    private static final long LOCK_MS = 15 * 60_000;

    private final TwoStepService twoStep;
    private final AuthService authService;
    private final JwtAuthFilter jwtAuthFilter;
    /** Its own, as the sign-in's: codes are guessed at here too. */
    private final PublicRateLimiter codeLimiter = new PublicRateLimiter();

    @Value("${app.jwt.expiration}")
    private long jwtExpiration;

    @Value("${app.cookie.secure:true}")
    private boolean cookieSecure;

    @Value("${app.cookie.same-site:Lax}")
    private String cookieSameSite;

    @Value("${app.cookie.domain:}")
    private String cookieDomain;

    @GetMapping
    public ResponseEntity<TwoStepService.Status> status(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(twoStep.status(principal.getUserId()));
    }

    /** A new secret to scan (a new phone needs a recent code). Nothing changes until it's confirmed. */
    @PostMapping("/setup")
    public ResponseEntity<TwoStepService.Setup> start(@AuthenticationPrincipal UserPrincipal principal,
                                                      HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(twoStep.start(principal.getUserId(), sid(request)));
    }

    /**
     * The app's first code turns it on, and the 10 recovery codes come back, once. Every other session
     * of the account ends (none of them gave a code); this one goes on with a new cookie.
     */
    @PostMapping("/confirm")
    public ResponseEntity<?> confirm(@AuthenticationPrincipal UserPrincipal principal,
                                     @Valid @RequestBody TwoStepCodeRequest body,
                                     HttpServletRequest request, HttpServletResponse response) {
        Long userId = principal.getUserId();
        if (!codeLimiter.allowUntilLocked(key(userId), WRONG_CODES, LOCK_MS)) return tooMany();
        String sid = sid(request);
        List<String> codes = twoStep.confirm(userId, sid, body.getCode());
        codeLimiter.forget(key(userId));
        String token = authService.endOtherSessions(userId, sid);
        JwtCookies.write(response, FirmHostResolver.requestHost(request), token, jwtExpiration / 1000, cookieSameSite,
                cookieSecure, cookieDomain);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("recoveryCodes", codes));
    }

    /** A code given again, so this session can make an owner's password link for the next while. */
    @PostMapping("/verify")
    public ResponseEntity<?> verify(@AuthenticationPrincipal UserPrincipal principal,
                                    @Valid @RequestBody TwoStepCodeRequest body,
                                    HttpServletRequest request) {
        Long userId = principal.getUserId();
        if (!codeLimiter.allowUntilLocked(key(userId), WRONG_CODES, LOCK_MS)) return tooMany();
        twoStep.verifyAgain(userId, sid(request), body.getCode());
        codeLimiter.forget(key(userId));
        return ResponseEntity.noContent().build();
    }

    private String sid(HttpServletRequest request) {
        JwtTokenProvider.Session session = jwtAuthFilter.currentSession(request);
        return session != null ? session.sid() : null;
    }

    private static String key(Long userId) {
        return "two-step:user:" + userId;
    }

    private static ResponseEntity<Map<String, String>> tooMany() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).cacheControl(CacheControl.noStore())
                .body(Map.of("error", "Too many wrong codes. Try again in 15 minutes."));
    }
}
