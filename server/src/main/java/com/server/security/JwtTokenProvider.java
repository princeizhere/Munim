package com.server.security;

import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

@Component
public class JwtTokenProvider {

    private final SecretKey key;
    private final long expiration;

    public JwtTokenProvider(
            @Value("${app.jwt.secret}") String secret,
            @Value("${app.jwt.expiration}") long expiration) {
        this.key = Keys.hmacShaKeyFor(Base64.getDecoder().decode(secret));
        this.expiration = expiration;
    }

    /**
     * A session token. {@code sid} names the sign-in session it belongs to, which signing
     * out ends on every address (see SessionRevocations); null = no session id, as before.
     * Issued no earlier than {@code validFrom} (the person's sessions_valid_from,
     * a whole second just after a password change; null = now). A token's issue time is
     * kept to the second, so one made in the same second as the change would otherwise
     * look older than it and count as signed out. It still expires a lifetime from now.
     * Who may open which firm is never in the token: it's read for every request (AccessCache).
     */
    public String generateToken(Long userId, String email, String sid, Instant validFrom) {
        Date now = new Date();
        Date issuedAt = validFrom != null && validFrom.isAfter(now.toInstant()) ? Date.from(validFrom) : now;
        Date expiryDate = new Date(now.getTime() + expiration);

        JwtBuilder builder = Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("email", email);
        if (sid != null) builder.claim("sid", sid);
        return builder
                .issuedAt(issuedAt)
                .expiration(expiryDate)
                .signWith(key)
                .compact();
    }

    public Long getUserIdFromToken(String token) {
        Claims claims = parseToken(token);
        return Long.parseLong(claims.getSubject());
    }

    /** The token's session id, or null for a token from before session ids. */
    public String getSid(String token) {
        return parseToken(token).get("sid", String.class);
    }

    /** When the token stops working. */
    public Instant getExpiresAt(String token) {
        Date expiresAt = parseToken(token).getExpiration();
        return expiresAt != null ? expiresAt.toInstant() : null;
    }

    public boolean validateToken(String token) {
        try {
            parseToken(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * What a valid token says, all read from one parse. {@code issuedAt} is
     * {@link Instant#EPOCH} for a token without an {@code iat} claim (it counts as the
     * oldest); {@code sid} is null for a token from before session ids.
     */
    public record Session(String token, Long userId, String sid, Instant issuedAt, Instant expiresAt) {}

    /**
     * The token's claims, parsed once, or null when it isn't valid (bad signature,
     * expired, garbled, no user id). Never throws: a token that expires while it's being
     * read is just invalid.
     */
    public Session read(String token) {
        if (token == null || token.isBlank()) return null;
        try {
            Claims claims = parseToken(token);
            Date issuedAt = claims.getIssuedAt();
            Date expiresAt = claims.getExpiration();
            return new Session(token, Long.parseLong(claims.getSubject()), claims.get("sid", String.class),
                    issuedAt != null ? issuedAt.toInstant() : Instant.EPOCH,
                    expiresAt != null ? expiresAt.toInstant() : null);
        } catch (JwtException | IllegalArgumentException e) {
            // IllegalArgumentException covers a subject that isn't a number.
            return null;
        }
    }

    /**
     * When the token was issued, or null when it isn't valid (bad signature, expired,
     * garbled). A valid token without an {@code iat} claim counts as the oldest.
     */
    public Instant getIssuedAt(String token) {
        try {
            Date issuedAt = parseToken(token).getIssuedAt();
            return issuedAt != null ? issuedAt.toInstant() : Instant.EPOCH;
        } catch (JwtException | IllegalArgumentException e) {
            return null;
        }
    }

    private Claims parseToken(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
