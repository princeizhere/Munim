package com.server.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Browsers an account has signed in on before. The account-wide limit on wrong passwords
 * (AuthController) doesn't apply on them, so someone who knows an owner's email can use
 * that limit up from elsewhere but can't shut the owner out of the browsers they use.
 * <p>
 * One cookie holds a mark for each of the last {@link #MAX_ACCOUNTS} accounts signed in on
 * the browser: {@code <user id>.<HMAC of it>}, keyed with the session secret, so a mark
 * can't be made up. HttpOnly, and sent to the sign-in routes only.
 */
@Component
public class KnownDevices {

    public static final String COOKIE = "munim_device";
    static final int MAX_ACCOUNTS = 5;
    private static final Duration KEPT_FOR = Duration.ofDays(365);
    private static final String PATH = "/api/v1/auth";

    private final SecretKeySpec key;
    private final boolean secure;
    private final String sameSite;

    public KnownDevices(@Value("${app.jwt.secret}") String secret,
                        @Value("${app.cookie.secure:true}") boolean secure,
                        @Value("${app.cookie.same-site:Lax}") String sameSite) {
        this.key = new SecretKeySpec(Base64.getDecoder().decode(secret), "HmacSHA256");
        this.sameSite = "none".equalsIgnoreCase(sameSite) ? "None" : "strict".equalsIgnoreCase(sameSite) ? "Strict" : "Lax";
        // SameSite=None is only accepted together with Secure (as for the session cookie).
        this.secure = secure || "None".equals(this.sameSite);
    }

    /** Whether the account has signed in on this browser before. */
    public boolean knows(HttpServletRequest request, Long userId) {
        byte[] mark = mark(userId).getBytes(StandardCharsets.UTF_8);
        for (String m : marks(request)) {
            if (MessageDigest.isEqual(mark, m.getBytes(StandardCharsets.UTF_8))) return true;
        }
        return false;
    }

    /** Remembers the account on this browser: its mark first, the oldest dropped past the limit. */
    public void remember(HttpServletRequest request, HttpServletResponse response, Long userId) {
        String mark = mark(userId);
        List<String> marks = new ArrayList<>(marks(request));
        marks.remove(mark);
        marks.add(0, mark);
        List<String> kept = marks.subList(0, Math.min(marks.size(), MAX_ACCOUNTS));
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, String.join("~", kept))
                .path(PATH).httpOnly(true).secure(secure).sameSite(sameSite).maxAge(KEPT_FOR).build().toString());
    }

    /** The marks the browser sent; anything that doesn't look like one is left out. */
    private static List<String> marks(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return List.of();
        for (Cookie c : cookies) {
            if (!COOKIE.equals(c.getName()) || c.getValue() == null || c.getValue().length() > 400) continue;
            return Arrays.stream(c.getValue().split("~")).filter(m -> m.matches("[0-9]{1,19}\\.[A-Za-z0-9_-]{22}"))
                    .limit(MAX_ACCOUNTS).toList();
        }
        return List.of();
    }

    /** The account's mark: its id and the first 16 bytes of an HMAC of it. */
    String mark(Long userId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            byte[] sig = mac.doFinal(("known-device:" + userId).getBytes(StandardCharsets.UTF_8));
            return userId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(sig, 16));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
