package com.server.service;

import com.server.exception.BadRequestException;
import com.server.model.PasswordToken;
import com.server.model.User;
import com.server.repository.PasswordTokenRepository;
import com.server.repository.UserRepository;
import com.server.security.Secrets;
import com.server.security.SessionRevocations;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * One-time links for choosing a password: the invite a new owner gets when their
 * organisation is set up, and resets made from the console. The token is 32
 * random bytes; only its SHA-256 is stored. A link works once, expires after
 * {@link #VALID_FOR}, and a newer link for the same person retires older ones. Any
 * password change retires every link the person still has ({@link #retireAll}).
 */
@Service
@RequiredArgsConstructor
public class PasswordTokenService {

    static final Duration VALID_FOR = Duration.ofHours(72);

    private final PasswordTokenRepository tokenRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final SessionRevocations revocations;
    /** See {@link #unusablePasswordHash}; made on first use. */
    private volatile String unusableHash;

    public record Issued(String token, Instant expiresAt) {}

    @Transactional
    public Issued issue(User user, PasswordToken.Purpose purpose, Long createdBy) {
        Instant now = Instant.now();
        tokenRepository.retireUnused(user.getId(), now);
        String token = Secrets.randomToken(32);
        Instant expiresAt = now.plus(VALID_FOR);
        tokenRepository.save(PasswordToken.builder()
                .user(user)
                .tokenHash(Secrets.sha256Hex(token))
                .purpose(purpose)
                .expiresAt(expiresAt)
                .createdBy(createdBy)
                .build());
        return new Issued(token, expiresAt);
    }

    /** The token's record if it can still be used, without using it. */
    @Transactional(readOnly = true)
    public Optional<PasswordToken> check(String token) {
        if (token == null || token.isBlank()) return Optional.empty();
        return tokenRepository.findByHash(Secrets.sha256Hex(token)).filter(t -> usable(t, Instant.now()));
    }

    /**
     * Uses the link: sets the password, ends every session the person had (a reset means
     * the old password may be known to someone else), and retires the token. Returns the
     * person, who is then signed in afresh.
     */
    @Transactional
    public User consume(String token, String newPassword) {
        PasswordToken t = (token == null || token.isBlank()) ? null
                : tokenRepository.findByHashForUpdate(Secrets.sha256Hex(token)).orElse(null);
        if (t == null || !usable(t, Instant.now())) {
            throw new BadRequestException("This link has expired or was already used. Ask for a new one.");
        }
        User user = t.getUser();
        if (!Boolean.TRUE.equals(user.getIsActive())) {
            throw new BadRequestException("This account is turned off. Please contact support.");
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        revocations.endAllSessions(user);
        userRepository.save(user);
        retireAll(user.getId());
        t.setUsedAt(Instant.now());
        return user;
    }

    /**
     * Retires every unused link the person has. Call it in the same transaction as any
     * password change (their own, a reset, or one their owner sets): a link made before
     * must never replace the password chosen since.
     */
    @Transactional
    public void retireAll(Long userId) {
        tokenRepository.retireUnused(userId, Instant.now());
    }

    /**
     * A password nobody knows, for accounts that will choose theirs through a link, and for removed
     * ones: the hash of a random secret that's never kept. Made once (BCrypt takes ~60 ms on purpose)
     * and shared; no password matches it either way.
     */
    public String unusablePasswordHash() {
        String hash = unusableHash;
        if (hash == null) unusableHash = hash = passwordEncoder.encode(Secrets.randomToken(32));
        return hash;
    }

    private static boolean usable(PasswordToken t, Instant now) {
        return t.getUsedAt() == null && t.getExpiresAt().isAfter(now);
    }
}
