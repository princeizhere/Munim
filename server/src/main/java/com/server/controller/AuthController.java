package com.server.controller;

import com.server.dto.auth.*;
import com.server.security.ClientIp;
import com.server.security.FirmHostResolver;
import com.server.security.JwtAuthFilter;
import com.server.security.JwtCookies;
import com.server.security.JwtTokenProvider;
import com.server.security.KnownDevices;
import com.server.security.SessionRevocations;
import com.server.security.UserPrincipal;
import com.server.service.AuthService;
import com.server.service.PublicRateLimiter;
import com.server.service.SignInHandoffService;
import com.server.util.Emails;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private static final int REDEEMS_PER_MINUTE = 30;
    /** Sign-ins per visitor, every attempt counted (room for a shop's staff behind one address). */
    private static final int LOGINS_PER_MINUTE = 30;
    /** Sign-ups from one visitor in an hour (a shop's few staff, never a script); app.signup.per-hour. */
    @org.springframework.beans.factory.annotation.Value("${app.signup.per-hour:10}")
    private int signupsPerHour;
    /**
     * Wrong passwords for one account from one visitor before that visitor is locked out of
     * it; a sign-in that works doesn't count. Only that visitor: someone who knows the email
     * can't lock the account's owner out from elsewhere.
     */
    private static final int FAILED_LOGINS_PER_VISITOR = 5;
    /** How long a visitor stays locked out of the account after its last wrong password. */
    private static final long LOCK_MS = 15 * 60_000;
    /**
     * Wrong passwords for one account from every visitor together, in an hour, before it's
     * refused on browsers it hasn't signed in on before (KnownDevices): guessing from many
     * addresses is slowed, and the owner's own browsers still sign in.
     */
    private static final int FAILED_LOGINS_PER_ACCOUNT_PER_HOUR = 20;
    /** Wrong current passwords (changing the password, email or mobile) before it's locked for {@link #LOCK_MS}. */
    private static final int FAILED_PASSWORD_CHECKS = 5;
    private static final int SET_PASSWORDS_PER_MINUTE = 20;
    /** A sign-in sent to an address that has none: a firm's, the app's ({@code app.}) or {@code www.}. */
    static final String SIGN_IN_ON_BASE = "SIGN_IN_ON_BASE";

    private final AuthService authService;
    private final JwtAuthFilter jwtAuthFilter;
    private final FirmHostResolver hostResolver;
    /** Its own: hand-over codes are guessed at here, nowhere else. */
    private final PublicRateLimiter redeemLimiter = new PublicRateLimiter();
    /** Its own: passwords are guessed at here (sign-in, one-time password links, the current password). */
    private final PublicRateLimiter passwordLimiter = new PublicRateLimiter();

    // Fields, so the controller can still be built by hand in tests.
    @Autowired private SignInHandoffService handoffService;
    @Autowired private SessionRevocations revocations;
    @Autowired private ClientIp clientIp;
    @Autowired private KnownDevices knownDevices;
    @Autowired private PublicHostController hosts;

    @Value("${app.jwt.expiration}")
    private long jwtExpiration;

    @Value("${app.cookie.secure:true}")
    private boolean cookieSecure;

    @Value("${app.cookie.same-site:Lax}")
    private String cookieSameSite;

    /** Shared sign-in across firm web addresses (see JwtCookies); empty = host-only cookie. */
    @Value("${app.cookie.domain:}")
    private String cookieDomain;

    // No public sign-up: shops and their Owner accounts are onboarded by the
    // platform admin (POST /api/v1/admin/merchants), and staff by the Owner.

    /**
     * Only on the base address (and the admin console's) with web addresses on: a firm's
     * address and the app's take their sign-in from there. Rate-limited per visitor (every attempt), per
     * account and visitor (wrong passwords), and per account (wrong passwords, except on
     * browsers it has signed in on before).
     */
    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request,
                                   HttpServletRequest httpRequest,
                                   HttpServletResponse response) {
        if (!hostResolver.signInAllowed(httpRequest)) return signInOnTheBaseAddress();
        String visitor = ClientIp.hash(clientIp.of(httpRequest));
        if (!passwordLimiter.allow("login:ip:" + visitor, LOGINS_PER_MINUTE, 60_000)) return tooManyAttempts();
        // Counted on the account the email finds, so every spelling the lookup matches counts
        // together; on the email itself when there's none. Hashed: keys of fixed length.
        Long userId = authService.accountId(request.getEmail());
        String account = ClientIp.hash(userId != null ? "user:" + userId : "email:" + Emails.normalize(request.getEmail()));
        // Counted before the password is checked, so attempts sent together can't all slip
        // through; taken back below when the sign-in works.
        String here = "login:account-visitor:" + ClientIp.hash(account + ":" + visitor);
        if (!passwordLimiter.allowUntilLocked(here, FAILED_LOGINS_PER_VISITOR, LOCK_MS)) {
            return tooManyAttempts("Too many wrong passwords. Sign-in is locked for 15 minutes.");
        }
        String everywhere = userId != null && knownDevices.knows(httpRequest, userId) ? null : "login:account:" + account;
        if (everywhere != null && !passwordLimiter.allow(everywhere, FAILED_LOGINS_PER_ACCOUNT_PER_HOUR, 60 * 60_000)) {
            passwordLimiter.forget(here); // never tried, so not a wrong password
            return tooManyAttempts("Too many wrong passwords for this account. Sign in on a device you've used before, "
                    + "or try again in an hour.");
        }
        Long requested = jwtAuthFilter.requestedFirm(httpRequest);
        LoginResponse result = authService.login(request, requested);
        passwordLimiter.forget(here);
        if (everywhere != null) passwordLimiter.forget(everywhere);
        addJwtCookie(httpRequest, response, result.getToken());
        knownDevices.remember(httpRequest, response, result.getUser().getId());
        return ResponseEntity.ok(rememberLastFirm(result.getUser(), requested));
    }

    /**
     * Sign up (anyone, no approval): makes the owner's account and their first firm, signs them in
     * (the same cookie as {@link #login}) and answers 201 with their profile, as a sign-in does.
     * At most {@code app.signup.per-hour} (10) an hour from one visitor.
     */
    @PostMapping("/signup")
    public ResponseEntity<?> signUp(@Valid @RequestBody com.server.dto.auth.SignUpRequest request,
                                    HttpServletRequest httpRequest,
                                    HttpServletResponse response) {
        if (!hostResolver.signInAllowed(httpRequest)) return signInOnTheBaseAddress();
        String visitor = ClientIp.hash(clientIp.of(httpRequest));
        if (!passwordLimiter.allow("signup:ip:" + visitor, signupsPerHour, 60 * 60_000)) {
            return tooManyAttempts("Too many sign-ups from here. Try again in an hour.");
        }
        LoginResponse result = authService.signUp(request);
        addJwtCookie(httpRequest, response, result.getToken());
        knownDevices.remember(httpRequest, response, result.getUser().getId());
        return ResponseEntity.status(HttpStatus.CREATED).body(result.getUser());
    }

    /**
     * Whether a one-time password link still works (shown before asking for the password).
     * A POST, so the token is never in a URL the server or a proxy logs.
     */
    @PostMapping("/set-password/check")
    public ResponseEntity<com.server.dto.access.LinkCheckResponse> checkPasswordLink(
            @RequestBody com.server.dto.access.LinkCheckRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(authService.checkLink(request.getToken()));
    }

    /**
     * Choose a password from a one-time link (new owner invite, or reset), then signed in.
     * Where signing in answers, as {@link #login}. Rate-limited per visitor.
     */
    @PostMapping("/set-password")
    public ResponseEntity<?> setPassword(@Valid @RequestBody com.server.dto.access.SetPasswordRequest request,
                                         HttpServletRequest httpRequest,
                                         HttpServletResponse response) {
        if (!hostResolver.signInAllowed(httpRequest)) return signInOnTheBaseAddress();
        if (!passwordLimiter.allow("set-password:ip:" + ClientIp.hash(clientIp.of(httpRequest)),
                SET_PASSWORDS_PER_MINUTE, 60_000)) {
            return tooManyAttempts();
        }
        Long requested = jwtAuthFilter.requestedFirm(httpRequest);
        LoginResponse result = authService.setPasswordWithLink(request.getToken(), request.getPassword(), requested);
        addJwtCookie(httpRequest, response, result.getToken());
        knownDevices.remember(httpRequest, response, result.getUser().getId());
        return ResponseEntity.ok(rememberLastFirm(result.getUser(), requested));
    }

    /**
     * Ends the session on every address of this browser, then clears this address's cookie.
     * When ending it fails, says so and keeps the cookie, so signing out can be tried again:
     * a cleared cookie would look signed out while the session still worked.
     */
    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpServletRequest request, HttpServletResponse response) {
        if (!endSession(request)) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
                    .body(Map.of("error", "Couldn't sign you out. Please try again."));
        }
        // Same attributes as login, so the browser matches and clears the cookie (both, when shared).
        setJwtCookie(request, response, "", 0);
        return ResponseEntity.ok().build();
    }

    /**
     * A one-time code that signs this person in on another of the app's addresses, in this
     * same session (see SignInHandoffService). Not found when that address needs no
     * hand-over (the shared cookie reaches it) or isn't one of the app's.
     * <p>
     * A token from before session ids has no session to carry over: signing out on the
     * other address couldn't end this one. It's refused and its cookie cleared, so the
     * person signs in again and gets a session.
     */
    @PostMapping("/handoff")
    public ResponseEntity<HandoffResponse> handoff(@AuthenticationPrincipal UserPrincipal principal,
                                                   @RequestBody HandoffRequest body,
                                                   HttpServletRequest request,
                                                   HttpServletResponse response) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        // The session the filter signed this request in with: its token isn't parsed again.
        JwtTokenProvider.Session session = jwtAuthFilter.currentSession(request);
        if (session == null || session.sid() == null) {
            setJwtCookie(request, response, "", 0);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).cacheControl(CacheControl.noStore()).build();
        }
        String code = handoffService.issue(principal.getUserId(), session.sid(), session.issuedAt(), body.getTarget());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new HandoffResponse(code));
    }

    /**
     * Uses a hand-over code on the address it was made for: signed in here, as with
     * {@link #login}. Public, and rate-limited per visitor.
     */
    @PostMapping("/handoff/redeem")
    public ResponseEntity<?> redeemHandoff(@RequestBody HandoffRedeemRequest body,
                                           HttpServletRequest httpRequest,
                                           HttpServletResponse response) {
        // Hashed: a key of fixed length, whatever the address came from.
        if (!redeemLimiter.allow("handoff:" + ClientIp.hash(clientIp.of(httpRequest)), REDEEMS_PER_MINUTE, 60_000)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).cacheControl(CacheControl.noStore())
                    .body(Map.of("error", "Too many requests"));
        }
        Long requested = jwtAuthFilter.requestedFirm(httpRequest);
        LoginResponse result = handoffService.redeem(body.getCode(), FirmHostResolver.requestHost(httpRequest), requested);
        addJwtCookie(httpRequest, response, result.getToken());
        return ResponseEntity.ok(rememberLastFirm(result.getUser(), requested));
    }

    /**
     * The signed-in person. On a firm's own address that firm, elsewhere the
     * {@code X-Shop-Id} header, only chooses which firm's details come back
     * (read-only): if it can't be opened, the default firm's details come back with
     * {@code selectionRejected = true}. With web addresses on, a firm that did open
     * becomes the person's last firm.
     */
    @GetMapping("/me")
    public ResponseEntity<UserResponse> getProfile(@AuthenticationPrincipal UserPrincipal principal,
                                                   HttpServletRequest request) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        Long requested = jwtAuthFilter.requestedFirm(request);
        UserResponse userResponse = authService.getProfile(principal.getUserId(), requested);
        return ResponseEntity.ok(rememberLastFirm(userResponse, requested));
    }

    /**
     * Where the page is and who is signed in, in one answer: what {@code GET /public/host} answers,
     * and what {@code GET /auth/me} answers (null when nobody is signed in). Every page load asks
     * this instead of those two, which a first visit to an address made one after the other. Counted
     * with {@code /public/host} per visitor.
     */
    @GetMapping("/session")
    public ResponseEntity<?> session(@AuthenticationPrincipal UserPrincipal principal, HttpServletRequest request) {
        if (!hosts.allowed(request)) return PublicHostController.tooMany();
        UserResponse me = null;
        if (principal != null) {
            Long requested = jwtAuthFilter.requestedFirm(request);
            me = rememberLastFirm(authService.getProfile(principal.getUserId(), requested), requested);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new SessionResponse(hosts.hostInfo(request), me));
    }

    /**
     * Every other session of the account ends (other devices, other addresses); this one
     * goes on with a new cookie in the same session.
     */
    @PostMapping("/change-password")
    public ResponseEntity<?> changePassword(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody ChangePasswordRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse response) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        ResponseEntity<?> refused = countPasswordCheck(principal.getUserId(), httpRequest);
        if (refused != null) return refused;
        JwtTokenProvider.Session session = jwtAuthFilter.currentSession(httpRequest);
        String sid = session != null ? session.sid() : null;
        String token = authService.changePassword(principal.getUserId(), request, sid);
        passwordLimiter.forget(passwordCheckKey(principal.getUserId()));
        addJwtCookie(httpRequest, response, token);
        return ResponseEntity.ok().build();
    }

    /**
     * Personal details (name, email, phone). A new email or mobile number also needs the
     * current password (AuthService#updateProfile), which is counted as on change-password.
     * Firm details: {@code PUT /api/v1/shop}.
     */
    @PutMapping("/profile")
    public ResponseEntity<?> updateProfile(
            @AuthenticationPrincipal UserPrincipal principal,
            HttpServletRequest httpRequest,
            @Valid @RequestBody UpdateProfileRequest request) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        boolean checksPassword = request.getCurrentPassword() != null && !request.getCurrentPassword().isEmpty();
        if (checksPassword) {
            ResponseEntity<?> refused = countPasswordCheck(principal.getUserId(), httpRequest);
            if (refused != null) return refused;
        }
        authService.updateProfile(principal.getUserId(), request);
        if (checksPassword) passwordLimiter.forget(passwordCheckKey(principal.getUserId()));
        return ResponseEntity.ok(authService.getProfile(principal.getUserId(), jwtAuthFilter.requestedFirm(httpRequest)));
    }

    /**
     * Counts a check of the signed-in person's current password, before it's made: per
     * visitor (every attempt) and per account (wrong ones; taken back once it's right), so a
     * session left open can't be used to guess the password. Null = go ahead; else the refusal.
     */
    private ResponseEntity<?> countPasswordCheck(Long userId, HttpServletRequest httpRequest) {
        if (!passwordLimiter.allow("password-check:ip:" + ClientIp.hash(clientIp.of(httpRequest)),
                LOGINS_PER_MINUTE, 60_000)) {
            return tooManyAttempts();
        }
        if (!passwordLimiter.allowUntilLocked(passwordCheckKey(userId), FAILED_PASSWORD_CHECKS, LOCK_MS)) {
            return tooManyAttempts("Too many wrong passwords. Try again in 15 minutes.");
        }
        return null;
    }

    private static String passwordCheckKey(Long userId) {
        return "password-check:user:" + userId;
    }

    /**
     * When the reply is for the firm that was asked for (it opened), remembers it as the
     * person's last firm. Called after the read-only profile was built, in a transaction
     * of its own; best effort, so a failed write never fails the sign-in or the profile.
     * Only with web addresses on: on one host nothing reads it, and switching firms there
     * (which asks for the profile) stays read-only, as before.
     */
    private UserResponse rememberLastFirm(UserResponse profile, Long requested) {
        if (!hostResolver.enabled()) return profile;
        if (requested == null || profile.isSelectionRejected() || profile.getSelectedFirm() == null
                || !requested.equals(profile.getSelectedFirm().getId())) {
            return profile;
        }
        // Read a moment ago in the profile: no write when it's already this firm.
        if (!requested.equals(profile.getLastShopId())) {
            try {
                authService.rememberLastFirm(profile.getId(), requested);
            } catch (DataAccessException | TransactionException e) {
                log.warn("Couldn't remember firm {} as user {}'s last firm: {}", requested, profile.getId(), e.getMessage());
            }
        }
        profile.setLastShopId(requested);
        return profile;
    }

    /**
     * Revokes the request's session (SessionRevocations), so its tokens stop working on
     * every address. False when that failed: the session still works.
     */
    private boolean endSession(HttpServletRequest request) {
        try {
            JwtTokenProvider.Session session = jwtAuthFilter.currentSession(request);
            if (session != null && session.sid() != null) revocations.revoke(session.sid(), session.expiresAt());
            return true;
        } catch (RuntimeException e) {
            log.warn("Couldn't end the session on sign-out: {}", e.getMessage());
            return false;
        }
    }

    /** A sign-in sent to a firm's address, the app's or www.: there's one sign-in, on the base address. */
    private ResponseEntity<Map<String, String>> signInOnTheBaseAddress() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
                .body(Map.of("error", "Sign in at " + hostResolver.baseDomain() + "/login", "code", SIGN_IN_ON_BASE));
    }

    private static ResponseEntity<Map<String, String>> tooManyAttempts() {
        return tooManyAttempts("Too many attempts. Try again in a few minutes.");
    }

    private static ResponseEntity<Map<String, String>> tooManyAttempts(String message) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).cacheControl(CacheControl.noStore())
                .body(Map.of("error", message));
    }

    private void addJwtCookie(HttpServletRequest request, HttpServletResponse response, String token) {
        setJwtCookie(request, response, token, jwtExpiration / 1000);
    }

    /** Writes the jwt cookie: shared across the cookie domain when this host is inside it, else host-only. */
    private void setJwtCookie(HttpServletRequest request, HttpServletResponse response, String value, long maxAgeSeconds) {
        JwtCookies.write(response, FirmHostResolver.requestHost(request), value, maxAgeSeconds, cookieSameSite,
                cookieSecure, cookieDomain);
    }
}
