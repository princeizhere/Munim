package com.server.ai;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Limits that keep the AI provider from being swamped by everyone at once (security review S-H8,
 * S-M16): how many voice sockets are open at once, in all and for one person, and how many paid
 * calls (reading a bill or dues photo, transcribing a voice clip) run at once. No firm has a limit
 * of its own (owner, 31 Oct 2026). Set in application.properties (app.ai.limits.*).
 */
@Component
@Slf4j
public class AiUsage {

    /** Why a voice socket isn't opened: its close reason, so at most 123 bytes. */
    static final String VOICE_USER_BUSY = "Voice is already on in another tab or phone. Stop it there, then try again.";
    static final String VOICE_ALL_BUSY = "Voice is busy right now. Please try again in a minute, or type the items.";
    public static final String CALLS_BUSY = "Many photos are being read right now. Please try again in a minute.";

    /** How long a paid call waits for a free place among those running at once (tests shorten it). */
    private long slotWaitMs = 20_000;

    @Value("${app.ai.limits.voice-at-once-per-user:5}")
    private int voicePerUser;
    @Value("${app.ai.limits.voice-at-once:200}")
    private int voiceAtOnce;
    @Value("${app.ai.limits.calls-at-once:16}")
    private int callsAtOnce;

    /** Places for paid calls running at once (callsAtOnce). */
    private Semaphore running;

    // Guarded by this.
    private final Map<Long, Integer> voiceOfUser = new HashMap<>();
    private int voiceOpen;

    @PostConstruct
    void init() {
        running = new Semaphore(Math.max(1, callsAtOnce), true);
        log.info("[AiUsage] At once: {} voice sockets ({} a person), {} photo and clip readings",
                voiceAtOnce, voicePerUser, callsAtOnce);
    }

    // ═══════════════════════════════════════════════════════════════ Voice

    /**
     * A voice socket opens for this person: null when it may (it is counted until
     * {@link #closeVoice}), else the message saying why not: too many sockets are open at once,
     * everyone's or the person's.
     */
    public synchronized String openVoice(Long userId) {
        String refused = voiceOpen >= voiceAtOnce ? VOICE_ALL_BUSY
                : voiceOfUser.getOrDefault(userId, 0) >= voicePerUser ? VOICE_USER_BUSY
                : null;
        if (refused != null) {
            log.warn("[AiUsage] Voice refused for user {}: {} open", userId, voiceOpen);
            return refused;
        }
        voiceOpen++;
        voiceOfUser.merge(userId, 1, Integer::sum);
        return null;
    }

    /** A socket {@link #openVoice} let open has closed. */
    public synchronized void closeVoice(Long userId) {
        voiceOpen--;
        voiceOfUser.computeIfPresent(userId, (id, n) -> n > 1 ? n - 1 : null);
    }

    // ═══════════════════════════════════════════════════════════════ Paid calls

    /** One paid call, and what it may throw. */
    @FunctionalInterface
    public interface Work<T, E extends Exception> {
        T run() throws E;
    }

    /**
     * Makes one paid AI call once a place is free among the calls running at once. Refused, with
     * 429 and a message to show, when no place frees up within 20 s.
     */
    public <T, E extends Exception> T call(Work<T, E> work) throws E {
        boolean placed;
        try {
            placed = running.tryAcquire(slotWaitMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            placed = false;
        }
        if (!placed) {
            log.warn("[AiUsage] No free place for a reading: {} running", callsAtOnce);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, CALLS_BUSY);
        }
        try {
            return work.run();
        } finally {
            running.release();
        }
    }
}
