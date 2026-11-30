package com.server.service;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.LongSupplier;

/**
 * Basic spam guard for public endpoints (no sign-in): counts recent attempts per
 * key (an IP hash, a phone number…) in memory and refuses once a key goes over
 * its limit for the window. Resets on restart and isn't shared between servers,
 * which is enough to stop casual abuse, not a firewall.
 * <p>
 * Each key keeps its own window, so tidying up after a caller with a short window
 * never drops another key's attempts that are still inside a longer one.
 * <p>
 * It never holds more than {@link #MAX_KEYS} keys. A key is dropped once its window has
 * passed; when the limit is reached anyway, the key closest to the end of its window
 * goes first, so a flood of one-minute keys can't clear a lock-out or a daily limit.
 */
@Component
public class PublicRateLimiter {

    static final int MAX_KEYS = 20_000;

    /** A key's recent attempts, oldest first, and the longest window it's counted over. */
    private static final class Bucket {
        final String key;
        final Deque<Long> times = new ArrayDeque<>();
        long windowMs;
        /** When none of its attempts counts any more: the last one plus the window. */
        long endsAt;

        Bucket(String key) {
            this.key = key;
        }
    }

    /** Every key, and the same buckets by when they end, soonest first. Both under this object's lock. */
    private final Map<String, Bucket> attempts = new HashMap<>();
    private final TreeSet<Bucket> byEnd = new TreeSet<>(
            Comparator.comparingLong((Bucket b) -> b.endsAt).thenComparing(b -> b.key));
    private final LongSupplier clock;

    public PublicRateLimiter() {
        this(System::currentTimeMillis);
    }

    /** With a clock the caller moves (tests). */
    PublicRateLimiter(LongSupplier clock) {
        this.clock = clock;
    }

    /** Records an attempt for {@code key}; false if it already had {@code max} in the last {@code windowMs}. */
    public synchronized boolean allow(String key, int max, long windowMs) {
        long now = clock.getAsLong();
        dropEnded(now);
        Bucket b = bucket(key);
        b.windowMs = Math.max(b.windowMs, windowMs);
        while (!b.times.isEmpty() && now - b.times.peekFirst() > windowMs) b.times.pollFirst();
        boolean allowed = b.times.size() < max;
        if (allowed) b.times.addLast(now);
        settle(b);
        return allowed;
    }

    /**
     * Like {@link #allow}, but a lock-out: once {@code key} has {@code max} attempts inside
     * {@code lockMs}, it's refused until {@code lockMs} after the last of them, then starts from zero.
     */
    public synchronized boolean allowUntilLocked(String key, int max, long lockMs) {
        long now = clock.getAsLong();
        dropEnded(now);
        Bucket b = bucket(key);
        b.windowMs = Math.max(b.windowMs, lockMs);
        boolean allowed = b.times.size() < max || now - b.times.peekLast() > lockMs;
        if (allowed) {
            while (!b.times.isEmpty() && now - b.times.peekFirst() > lockMs) b.times.pollFirst();
            b.times.addLast(now);
        }
        settle(b);
        return allowed;
    }

    /**
     * Takes back one attempt recorded for {@code key}, for an attempt that turned out
     * fine (a sign-in that worked), so only the failed ones count against the limit.
     */
    public synchronized void forget(String key) {
        Bucket b = attempts.get(key);
        if (b == null) return;
        byEnd.remove(b);
        b.times.pollLast();
        settle(b);
    }

    /** How many keys are kept (tests). */
    synchronized int size() {
        return attempts.size();
    }

    /**
     * The key's bucket, taken out of {@link #byEnd} while it changes ({@link #settle} puts it
     * back). A new key at the limit first makes room: the key closest to its end goes.
     */
    private Bucket bucket(String key) {
        Bucket b = attempts.get(key);
        if (b != null) {
            byEnd.remove(b);
            return b;
        }
        if (attempts.size() >= MAX_KEYS) {
            Bucket first = byEnd.pollFirst();
            if (first != null) attempts.remove(first.key);
        }
        b = new Bucket(key);
        attempts.put(key, b);
        return b;
    }

    /** Back in {@link #byEnd} with its new end, or dropped when it holds no attempt. */
    private void settle(Bucket b) {
        if (b.times.isEmpty()) {
            attempts.remove(b.key);
            return;
        }
        b.endsAt = b.times.peekLast() + b.windowMs;
        byEnd.add(b);
    }

    /** Drops the keys with no attempt left inside their own window: each one once, soonest first. */
    private void dropEnded(long now) {
        while (!byEnd.isEmpty() && byEnd.first().endsAt < now) attempts.remove(byEnd.pollFirst().key);
    }
}
