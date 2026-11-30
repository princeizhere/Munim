package com.server.handler;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.server.dto.voice.VoiceCommandResponse;
import com.server.security.AccessCache;
import com.server.security.AccessChangedEvent;
import com.server.security.FirmHost;
import com.server.security.FirmHostResolver;
import com.server.security.HostKind;
import com.server.security.JwtAuthFilter;
import com.server.security.JwtCookies;
import com.server.security.JwtTokenProvider;
import com.server.security.Permission;
import com.server.security.RolePermissions;
import com.server.security.SessionRevocations;
import com.server.ai.AiUsage;
import com.server.ai.OpenAiSpeechStream;
import com.server.ai.SpeechStream;
import com.server.ai.VoiceLlm;
import com.server.service.SarvamLlmParserService;
import com.server.service.CommandParserService;
import com.server.util.Hinglish;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.nio.ByteBuffer;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Relays the browser's microphone to Sarvam speech-to-text and turns what it hears into bill lines.
 * With the voice job on OpenAI (AI_VOICE_PROVIDER, else AI_PROVIDER) the speech service is OpenAI's Realtime transcription instead
 * ({@link SpeechStream}): it keeps the same model of flushes and answers, so "Sarvam" below stands
 * for whichever service is in use.
 * <p>
 * The browser splits speech into utterances with {@code {"type":"flush"}} (sent on a pause, or on
 * Stop); utterance n is everything heard between flush n-1 and flush n, numbered from 1 per socket.
 * Messages to the browser ({@code utterance} is a new field, and {@code utterance_end} a new type):
 * <ul>
 *   <li>{@code connected}: the speech service is ready. Audio sent before it is held (a few
 *       seconds' worth) and passed on, in order, once it is;</li>
 *   <li>{@code transcript} {text, utterance}: what has been heard of that utterance so far;</li>
 *   <li>{@code interim_result} {text, products, utterance}: a quick name-only match while it is spoken;</li>
 *   <li>{@code result} {text, products, utterance, unresolved?}: its final parse, once per utterance with words;</li>
 *   <li>{@code utterance_end} {utterance, unresolved?}: (new) it ended with nothing to parse;</li>
 *   <li>{@code late_transcript} {utterance, text}: (new) words Sarvam sent for an utterance after it
 *       ended unresolved. They are never parsed: the bill may have moved on.</li>
 *   <li>{@code hearing} {utterance}: (new) its answer is late because the line to the speech service
 *       is slow; it is still waited for (up to MAX_ANSWER_WAIT_MS), so the page shows "still hearing".</li>
 * </ul>
 * Audio comes as text ({@code {"audio":{...}}}, base64) or, from newer pages, as a binary message of
 * raw 16 kHz 16-bit little-endian mono PCM: a quarter smaller on the phone's upload.
 * Every flush is answered by exactly one {@code result} or {@code utterance_end} for its utterance,
 * in utterance order, and no {@code interim_result} for an utterance is sent after its flush. (A
 * flush while MAX_PENDING_UTTERANCES are still waiting for theirs gets an empty
 * {@code utterance_end}, and its words go with the next utterance: see takeFlush.)
 * {@code unresolved: true} (new, optional) means the speech service didn't answer the flush in time:
 * the final has only what was heard by then (perhaps nothing), and the rest of what was said is lost.
 * <p>
 * Sarvam transcribes asynchronously: the transcript of the audio before a flush can arrive after
 * the flush (the flush itself makes Sarvam finish that audio, see {@code flush_signal}). So a flush
 * only closes its utterance; the final parse runs when Sarvam's answer to the flush (its next
 * transcript: it answers in order) comes in. Sarvam also ends an utterance on its own: its words
 * then come just before the flush, and the flush gets no answer at all
 * ({@link SpeechStream#answersEveryFlush}). So an utterance whose words came is whole when the
 * short wait for a trailing part runs out; one flushed with no speech still to transcribe (Sarvam
 * says when it hears speech) ends empty when its wait runs out. Any other with nothing heard by the
 * end of its wait ends unresolved, but keeps its place in line for a while, so a late answer is still recognised as its
 * own and dropped, never taken for the next utterance's words; for Sarvam only until the next
 * flush, since what comes after that is the next utterance's.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class VoiceStreamHandler extends TextWebSocketHandler {

    /**
     * After a flush, how long to wait for Sarvam's transcript of an utterance nothing was heard of
     * yet (SarvamSpeechStream; OpenAI's wait is openai.transcribe.answer-wait-ms).
     */
    public static final long FLUSH_ANSWER_WAIT_MS = 2000;
    /** …and of one already heard: only a trailing part of it can still be on its way. */
    public static final long FLUSH_TRAILING_WAIT_MS = 600;
    /**
     * After that wait ran out (the utterance ended unresolved), how long Sarvam's late answer to
     * its flush is still recognised as its own. Past this, Sarvam is taken never to answer it. For
     * Sarvam the next flush ends this too (see takeLateWindows).
     */
    static final long LATE_ANSWER_WAIT_MS = 6000;
    /**
     * The longest wait for a flush's answer while the line to the speech service is slow (its
     * sends still queued, or OpenAI, which answers every flush, still connected): the answer is
     * waited for, not dropped, so words on a slow line arrive late instead of vanishing. Finals
     * stay in utterance order, so later utterances wait behind it.
     */
    static final long MAX_ANSWER_WAIT_MS = 15000;
    /** While the line is slow, how often the wait is looked at again. */
    static final long SLOW_LINE_STEP_MS = 1000;
    /** A binary audio message at most: 4096 samples of 16-bit PCM is 8 KB; more for a slower microphone's resample. */
    public static final int MAX_BINARY_BYTES = 32 * 1024;
    /** The rate of binary audio: the page always sends 16 kHz. */
    static final int BINARY_SAMPLE_RATE = 16000;
    /** What is held while the speech service connects: about 6 s of 16 kHz PCM (as base64 JSON). Flushes count too. */
    static final int MAX_HELD_CHARS = 256 * 1024;
    /** Messages queued for the speech service at most (each waits for the one before); past this they are dropped. Flushes count too. */
    static final int MAX_QUEUED_SENDS = 256;
    /**
     * And chars queued at most: about 25 s of 16 kHz audio for one socket (a slow speech service),
     * and 32 MB for every socket together. Past either, audio is dropped (the browser is told).
     */
    static final int MAX_QUEUED_CHARS = 1024 * 1024;
    static final long MAX_QUEUED_CHARS_ALL = 32L * 1024 * 1024;
    /** Final parses (the LLM call can take seconds) running at once, for every socket together; more wait their turn. */
    static final int PARSE_THREADS = 32;
    static final int INTERIM_THREADS = 4;
    static final int INTERIM_WAITING = 64;
    /**
     * The largest message from the browser: WebSocketConfig sets it as the socket's limit, which
     * closes the socket on a bigger one. An audio message is 4096 samples of 16-bit PCM as
     * base64 JSON, about 11 KB (22 KB if the microphone runs at 8 kHz); a flush is a few bytes.
     */
    public static final int MAX_MESSAGE_CHARS = 64 * 1024;
    /**
     * Flushed utterances waiting for their final result at most, per socket: each counts until its
     * final message is out, whether it still waits for its transcript, is queued for parsing or is
     * being parsed. A flush past this isn't passed on and makes nothing new to wait for (see takeFlush).
     */
    static final int MAX_PENDING_UTTERANCES = 8;
    /** An utterance's text is kept to what the parser reads; words past it are dropped. */
    static final int MAX_UTTERANCE_CHARS = CommandParserService.MAX_COMMAND_CHARS;

    private final JwtTokenProvider jwtTokenProvider;
    private final AccessCache accessCache;
    private final FirmHostResolver hostResolver;
    private final SessionRevocations revocations;
    private final CommandParserService commandParserService;
    /** The speech service and the voice parser of the voice job's provider (AI_VOICE_PROVIDER, else AI_PROVIDER). */
    private final SpeechStream speech;
    private final VoiceLlm voiceLlm;
    /** How many sockets are open at once, everyone's and each person's (app.ai.limits.*). */
    private final AiUsage usage;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /** Connects every socket to the speech service: one client (and its thread) for them all. */
    private HttpClient upstreamClient = HttpClient.newHttpClient();
    /** What every socket has queued for the speech service, in chars (MAX_QUEUED_CHARS_ALL). */
    private final AtomicLong queuedChars = new AtomicLong();

    // Per browser-session state
    /** Each socket's connection to the speech service, whichever provider (the name is older). */
    private final Map<String, WebSocket> sarvamConnections = new ConcurrentHashMap<>();
    private final Map<String, Long> sessionShopIds = new ConcurrentHashMap<>();
    private final Map<String, Long> sessionUserIds = new ConcurrentHashMap<>();
    /** The sign-in session behind each socket, when its token has one (see SessionRevocations). */
    private final Map<String, String> sessionSids = new ConcurrentHashMap<>();
    /** When each socket's token was issued: a password change or reset since then signs it out. */
    private final Map<String, Instant> sessionIssuedAt = new ConcurrentHashMap<>();
    /** When each socket's token expires: the socket is closed then (see expired). */
    private final Map<String, Instant> sessionExpiresAt = new ConcurrentHashMap<>();
    /** The close of each socket at its token's expiry. */
    private final Map<String, ScheduledFuture<?>> expiryCloses = new ConcurrentHashMap<>();
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    /** The transcript of each socket's open utterance (guarded by the socket's {@link Utterances}). */
    private final Map<String, StringBuilder> transcriptBuffers = new ConcurrentHashMap<>();
    private final Map<String, String> lastParsedTranscripts = new ConcurrentHashMap<>();
    private final Map<String, Utterances> utterances = new ConcurrentHashMap<>();
    /** Each socket's way to the speech service (see Uplink). */
    private final Map<String, Uplink> uplinks = new ConcurrentHashMap<>();

    /** Ends the wait for a flushed utterance's transcript. */
    private final ScheduledExecutorService flushTimers = Executors.newSingleThreadScheduledExecutor(daemon("voice-flush"));
    /** Final parsing (the LLM call can take seconds), off the socket threads. */
    private final ExecutorService parsing = Executors.newFixedThreadPool(PARSE_THREADS, daemon("voice-parse"));
    /**
     * Interim matches (catalogue lookups while an utterance is spoken), on threads of their own: never
     * on the JVM's shared pool, which they'd block. Only the latest few wait; an older one is
     * dropped when more come (the next transcript, or the final result, replaces it anyway).
     */
    private final ExecutorService interim = new ThreadPoolExecutor(INTERIM_THREADS, INTERIM_THREADS, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(INTERIM_WAITING), daemon("voice-interim"), new ThreadPoolExecutor.DiscardOldestPolicy());

    /**
     * One socket's utterances. Lock it to read or change it, or the socket's transcript buffer.
     * When locking the socket's {@link Uplink} too, lock that first.
     */
    private static final class Utterances {
        /** The utterance being heard now. */
        int open = 1;
        /**
         * Flushed utterances whose answer from Sarvam hasn't come, oldest first: Sarvam answers
         * flushes in order, so its next transcript is the first one's. One that ended unresolved
         * keeps its place for LATE_ANSWER_WAIT_MS (for Sarvam, only until the next flush), so its
         * late answer is never taken for later words.
         */
        final Deque<Closing> awaiting = new ArrayDeque<>();
        /** Flushed utterances not resolved yet, or resolved behind one that isn't, oldest first: finals go out in this order. */
        final Deque<Closing> unfinished = new ArrayDeque<>();
        /** Final results go out one after another, in utterance order. */
        CompletableFuture<Void> finals = CompletableFuture.completedFuture(null);
        /**
         * Flushed utterances whose final message isn't out yet: those in {@link #unfinished}, and
         * those whose final is queued on {@link #finals} or being parsed. MAX_PENDING_UTTERANCES caps it.
         */
        int pending;
        /**
         * The newest of those: a flush past the cap ends right after its final (see takeFlush).
         * Finals go out in order, so while any is pending, this one's isn't out yet.
         */
        Closing newest;
        /** The browser has gone. */
        boolean ended;
    }

    /** A flushed utterance waiting for the rest of its transcript. */
    private static final class Closing {
        final int id;
        final StringBuilder text;
        /**
         * Flushes that came after this one while too many utterances were waiting (see takeFlush):
         * the utterances numbered just after this one, which end empty right after its final.
         */
        int merged;
        ScheduledFuture<?> timer;
        /** Its flush is still held (the speech service is connecting): the wait starts once it's sent. */
        boolean held;
        /**
         * Sent when the service had no speech still to transcribe (SpeechStream.Link#speechPending):
         * a flush after a beep or a cough, or after words already sent. No answer comes for it.
         */
        boolean silent;
        /** Nothing more is waited for: its final can go out (once every earlier one's has). */
        boolean resolved;
        /** When the wait for its answer started (System.nanoTime), for MAX_ANSWER_WAIT_MS. */
        long waitFrom;
        /** The browser was told its answer is late (hearing). */
        boolean toldSlow;
        /** Its wait was stretched while sends to the service were queued (see slowLineWait). */
        boolean behind;
        /**
         * Resolved without Sarvam's answer, when one was to come: what was said may be missing from
         * it. (Not when Sarvam sent its words ahead of the flush: see noAnswer.)
         */
        boolean unresolved;

        Closing(int id, String text) {
            this.id = id;
            this.text = new StringBuilder(text);
        }
    }

    /** How a flush reached the speech service. */
    private enum Delivery {
        /** Sent: its answer can come. */
        SENT,
        /** Held until the speech service is connected. */
        HELD,
        /** There is no speech service: no answer can come. */
        NONE
    }

    /**
     * One socket's way to the speech service. While the handshake is going on, what the browser
     * sends is held (up to MAX_HELD_CHARS of audio) and sent, in order, once it's connected.
     * Lock it to read or change it; when locking the socket's {@link Utterances} too, lock this first.
     */
    private static final class Uplink {
        /** Puts the browser's messages to the speech service, and reads its answers (see SpeechStream.Link). */
        final SpeechStream.Link link;
        /** The speech service's name, for the log. */
        final String service;
        /** The handshake with the speech service is going on. */
        boolean connecting;
        /** What the browser sent meanwhile, in order. */
        final Deque<String> held = new ArrayDeque<>();
        int heldChars;
        /** Some audio was dropped (too much held, or queued): the browser has been told. */
        boolean lostAudio;
        /** Audio came with no speech service to send it to (logged once). */
        boolean warnedNone;
        /** The browser has gone. */
        boolean closed;
        /**
         * Sends go out one at a time, in order: java.net.http.WebSocket fails a send made while
         * another is still pending ("Send pending"), which would drop audio.
         */
        CompletableFuture<?> sending = CompletableFuture.completedFuture(null);
        final AtomicInteger queued = new AtomicInteger();
        /** Chars of what is queued (MAX_QUEUED_CHARS); counted in {@link #allQueued} too, until sent or the browser has gone. */
        long queuedChars;
        /** What every socket has queued, in chars (MAX_QUEUED_CHARS_ALL). */
        final AtomicLong allQueued;

        Uplink(SpeechStream.Link link, String service, AtomicLong allQueued) {
            this.link = link;
            this.service = service;
            this.allQueued = allQueued;
        }

        /** Holds a message while connecting; false if too much is held already (audio or flush alike). */
        boolean hold(String payload) {
            if (heldChars + payload.length() > MAX_HELD_CHARS) return false;
            held.addLast(payload);
            heldChars += payload.length();
            return true;
        }

        /**
         * Queues a message for the speech service; false if it's {@code droppable} and too much is
         * queued (messages or chars, this socket's or everyone's). Only what was held while
         * connecting (already within MAX_HELD_CHARS) isn't droppable. Call with this locked.
         */
        boolean send(WebSocket ws, String payload, boolean droppable) {
            int size = payload.length();
            if (droppable && (queued.get() >= MAX_QUEUED_SENDS || queuedChars + size > MAX_QUEUED_CHARS
                    || allQueued.get() + size > MAX_QUEUED_CHARS_ALL)) return false;
            queued.incrementAndGet();
            queuedChars += size;
            allQueued.addAndGet(size);
            sending = sending
                    .thenCompose(x -> ws.sendText(payload, true))
                    .handle((x, e) -> {
                        queued.decrementAndGet();
                        unqueue(size);
                        if (e != null) log.warn("[VoiceWS] Send to {} failed: {}", service, e.getMessage());
                        return null;
                    });
            return true;
        }

        /** A queued message is out, or failed: it no longer counts (nothing does once the browser has gone, see letGo). */
        private synchronized void unqueue(int size) {
            if (closed) return;
            queuedChars -= size;
            allQueued.addAndGet(-size);
        }

        /**
         * The browser has gone: nothing more is held or sent, and what is still queued (a stalled
         * speech service may never take it) stops counting in everyone's total. Call with this locked.
         */
        void letGo() {
            closed = true;
            held.clear();
            heldChars = 0;
            allQueued.addAndGet(-queuedChars);
            queuedChars = 0;
        }
    }

    private static ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    @PreDestroy
    void shutdownExecutors() {
        flushTimers.shutdownNow();
        parsing.shutdownNow();
        interim.shutdownNow();
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String query = session.getUri() != null ? session.getUri().getQuery() : null;
        // The newest valid jwt cookie (a browser can send two, see JwtCookies), else ?token=.
        // Either way, never one whose session was ended by signing out.
        // Parsed once: the user and sid below come from this, never from the token again.
        JwtTokenProvider.Session signedIn = JwtCookies.pick(jwtCookies(session), jwtTokenProvider, revocations);
        if (signedIn == null) {
            String param = extractParam(query, "token");
            signedIn = param == null ? null : JwtCookies.pick(List.of(param), jwtTokenProvider, revocations);
        }

        if (signedIn == null) {
            log.warn("[VoiceWS] Invalid or missing JWT for session {}", session.getId());
            session.close(CloseStatus.NOT_ACCEPTABLE);
            return;
        }

        // On a firm's own address the host names the firm; elsewhere ?shopId= does (the
        // tab's selected firm). Either way it must be one this person can open right
        // now — the same checks JwtAuthFilter makes per request.
        Long userId = signedIn.userId();
        AccessCache.UserAccess access = accessCache.get(userId);
        if (access != null && !access.accepts(signedIn.issuedAt())) {
            log.warn("[VoiceWS] Token from before a password change or reset for session {}", session.getId());
            session.close(CloseStatus.NOT_ACCEPTABLE);
            return;
        }
        FirmHost host = hostResolver.resolveName(handshakeHost(session));
        if (host.kind() == HostKind.UNKNOWN) {
            log.warn("[VoiceWS] No firm at this address for user {} (session {})", userId, session.getId());
            session.close(CloseStatus.POLICY_VIOLATION.withReason("No firm at this address"));
            return;
        }
        String requested = extractParam(query, "shopId");
        Long shopId;
        if (host.isFirm()) {
            if (StringUtils.hasText(requested) && !host.shopId().equals(JwtAuthFilter.parseId(requested))) {
                // Log the parsed id, never the raw query text (it could carry line breaks into the log).
                log.warn("[VoiceWS] Firm {} asked for on firm {}'s address (session {})",
                        JwtAuthFilter.parseId(requested), host.shopId(), session.getId());
                session.close(CloseStatus.POLICY_VIOLATION.withReason("This page belongs to another firm"));
                return;
            }
            shopId = host.shopId();
        } else {
            shopId = JwtAuthFilter.parseId(requested);
            if (shopId == null) shopId = onlyOpenFirm(access); // older app versions send no firm
        }
        if (!mayUse(access, shopId)) {
            log.warn("[VoiceWS] No access to firm {} for user {} (session {})", shopId, userId, session.getId());
            session.close(CloseStatus.POLICY_VIOLATION.withReason("No access to this firm"));
            return;
        }
        // How many sockets are open at once, everyone's and the person's (AiUsage): the close says
        // why, for the browser to show. Counted from here until afterConnectionClosed.
        String refused = usage.openVoice(userId);
        if (refused != null) {
            session.close(CloseStatus.SERVICE_OVERLOAD.withReason(refused));
            return;
        }
        sessionShopIds.put(session.getId(), shopId);
        sessionUserIds.put(session.getId(), userId);
        if (signedIn.sid() != null) sessionSids.put(session.getId(), signedIn.sid());
        sessionIssuedAt.put(session.getId(), signedIn.issuedAt());
        sessions.put(session.getId(), session);
        transcriptBuffers.put(session.getId(), new StringBuilder());
        utterances.put(session.getId(), new Utterances());
        Uplink uplink = new Uplink(speech.open(), speech.name(), queuedChars);
        uplinks.put(session.getId(), uplink);
        // The token was checked once, here: the socket is closed when it expires, as signing out
        // would (a REST request with it is refused from then on too).
        if (signedIn.expiresAt() != null) {
            sessionExpiresAt.put(session.getId(), signedIn.expiresAt());
            long ms = Math.max(0, Duration.between(Instant.now(), signedIn.expiresAt()).toMillis());
            expiryCloses.put(session.getId(), flushTimers.schedule(
                    () -> parsing.execute(() -> closeSignedOut(session)), ms, TimeUnit.MILLISECONDS));
        }

        log.info("[VoiceWS] Browser connected: session={}, shopId={}", session.getId(), shopId);
        connectUpstream(session, uplink);
    }

    /** Opens the socket's connection to the speech service (SpeechStream: where, and with which key). */
    private void connectUpstream(WebSocketSession browserSession, Uplink uplink) {
        if (!speech.configured()) {
            log.error("[VoiceWS] {} API key not configured", speech.name());
            // The page never hears which service or key (owner, 4 Nov 2026): the log above has it.
            sendToBrowser(browserSession, Map.of("type", "error", "message", "Voice isn't working right now. Please try again later."));
            return;
        }

        URI url = speech.url();
        log.info("[VoiceWS] Connecting to {}: {}", speech.name(), url);

        // Until the handshake is done, what the browser sends is held (see Uplink).
        synchronized (uplink) {
            uplink.connecting = true;
        }
        CompletableFuture<WebSocket> handshake;
        try {
            WebSocket.Builder builder = upstreamClient.newWebSocketBuilder();
            speech.headers().forEach(builder::header);
            builder.connectTimeout(Duration.ofSeconds(10));
            handshake = builder.buildAsync(url, new SarvamListener(browserSession));
        } catch (Exception e) {
            handshake = CompletableFuture.failedFuture(e);
        }
        handshake.whenComplete((ws, err) -> upstreamReady(browserSession, uplink, ws, err));
    }

    /**
     * The handshake with Sarvam is done. Connected: what the browser sent meanwhile goes out, in
     * order, and only then does new audio go straight through. Failed: the held audio is lost, and
     * the utterances flushed meanwhile end unresolved (no answer can come for them).
     */
    private void upstreamReady(WebSocketSession browserSession, Uplink uplink, WebSocket ws, Throwable err) {
        String id = browserSession.getId();
        boolean gone;
        synchronized (uplink) {
            uplink.connecting = false;
            // An expired token's socket is being closed: what it held isn't sent.
            gone = uplink.closed || isExpired(id);
            if (err == null && !gone) {
                // The service's own opening (OpenAI: the session's settings) goes before anything held.
                for (String payload : uplink.link.opening()) uplink.send(ws, payload, false);
                for (String payload : uplink.held) uplink.send(ws, payload, false);
                sarvamConnections.put(id, ws);
                startHeldWaits(browserSession);
            } else if (!gone) {
                giveUpHeld(browserSession);
            }
            uplink.held.clear();
            uplink.heldChars = 0;
        }
        if (gone) {
            // The browser left during the handshake.
            if (ws != null) ws.sendClose(WebSocket.NORMAL_CLOSURE, "Browser disconnected");
            return;
        }
        if (err != null) {
            Throwable cause = err.getCause() != null ? err.getCause() : err;
            // Build a useful diagnostic — HttpClient's WebSocketHandshakeException
            // exposes the raw HTTP response (status + body) but its getMessage() is null.
            // It goes to the log only: the browser never sees the service's answer.
            String diag = describeHandshakeFailure(cause);
            log.error("[VoiceWS] Failed to connect to {}: {}", speech.name(), diag, cause);
            sendToBrowser(browserSession, Map.of(
                    "type", "error",
                    "message", "Couldn't reach the speech service. Please try again in a minute."));
        } else {
            log.info("[VoiceWS] {} WS connected for session {}", speech.name(), id);
            sendToBrowser(browserSession, Map.of("type", "connected"));
        }
    }

    /**
     * Sarvam rejects bad keys with an HTTP error during the WS handshake.
     * java.net.http throws a WebSocketHandshakeException whose getMessage() is null but
     * which carries the raw HttpResponse — extract status + body so the log says why.
     */
    private String describeHandshakeFailure(Throwable cause) {
        String type = cause.getClass().getSimpleName();
        String msg = cause.getMessage();
        if (cause instanceof java.net.http.WebSocketHandshakeException whe) {
            try {
                java.net.http.HttpResponse<?> resp = whe.getResponse();
                String body = resp.body() == null ? "" : String.valueOf(resp.body());
                if (body.length() > 300) body = body.substring(0, 300) + "…";
                return "HTTP " + resp.statusCode() + " from " + speech.name() + " handshake"
                        + (body.isBlank() ? "" : " — body: " + body);
            } catch (Exception ignored) {
                // fall through to generic message
            }
        }
        return type + (msg == null ? " (no message — check server logs for stack trace)" : ": " + msg);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        String payload = message.getPayload();
        if (!uplinks.containsKey(session.getId())) return; // refused, or gone
        try {
            JsonNode json = objectMapper.readTree(payload);
            boolean flush = "flush".equals(json.path("type").asString(""));
            if (!flush && !json.has("audio")) return; // only audio and flushes are passed on
            if (!flush && !wellFormedAudio(json.path("audio"))) return; // dropped before any speech service reads it
            relay(session, payload, flush);
        } catch (Exception e) {
            log.error("[VoiceWS] Error handling browser message: {}", e.getMessage());
        }
    }

    /**
     * Audio as raw PCM (16 kHz, 16-bit little-endian, mono): passed on exactly as the same audio
     * sent as text would be, so both speech services, the hold while connecting and the queue
     * limits treat it alike. A malformed one (empty, odd length, too big) is dropped.
     */
    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        if (!uplinks.containsKey(session.getId())) return; // refused, or gone
        String audio = binaryAudio(message.getPayload());
        if (audio == null) return;
        try {
            relay(session, audio, false);
        } catch (Exception e) {
            log.error("[VoiceWS] Error handling browser audio: {}", e.getMessage());
        }
    }

    /** A binary audio message as the text audio message it stands for; null when it isn't PCM we take. */
    public static String binaryAudio(ByteBuffer payload) {
        int n = payload.remaining();
        if (n == 0 || n % 2 != 0 || n > MAX_BINARY_BYTES) return null;
        byte[] pcm = new byte[n];
        payload.duplicate().get(pcm);
        return "{\"audio\":{\"data\":\"" + Base64.getEncoder().encodeToString(pcm)
                + "\",\"encoding\":\"audio/wav\",\"sample_rate\":" + BINARY_SAMPLE_RATE + "}}";
    }

    /** Passes one browser message (audio, or a flush) on to the speech service, or holds it while that connects. */
    private void relay(WebSocketSession session, String payload, boolean flush) {
        String id = session.getId();
        Uplink uplink = uplinks.get(id);
        if (uplink == null) return; // refused, or gone
        if (expired(session)) return; // nothing is relayed once the token has expired

        boolean lost = false;
        boolean tell;

        // One message at a time per socket, against the handshake finishing (upstreamReady):
        // each is sent, or held to be sent after what was held before it.
        synchronized (uplink) {
            // Too many utterances waiting for their final: this flush isn't passed on.
            if (flush && !takeFlush(session)) return;
            // A flush goes out as the service's own small message, never the browser's; audio
            // as the service takes it (for Sarvam, as sent).
            String outgoing = flush ? uplink.link.flush() : uplink.link.audio(payload);
            if (outgoing == null) return; // audio that couldn't be read
            WebSocket sarvamWs = sarvamConnections.get(id);
            Delivery delivery;
            if (sarvamWs != null) {
                // Audio, or a flush (Sarvam finishes the audio so far; its transcript of it may come after this).
                // Either is dropped when too much is queued: a flush that isn't sent gets no answer.
                lost = !uplink.send(sarvamWs, outgoing, true);
                delivery = lost ? Delivery.NONE : Delivery.SENT;
            } else if (uplink.connecting) {
                lost = !uplink.hold(outgoing);
                delivery = lost ? Delivery.NONE : Delivery.HELD;
            } else {
                delivery = Delivery.NONE;
                if (!flush && !uplink.warnedNone) {
                    uplink.warnedNone = true;
                    log.warn("[VoiceWS] No {} connection for session {}", speech.name(), id);
                }
            }
            if (flush && delivery == Delivery.NONE) uplink.link.flushUnsent();
            if (flush) closeUtterance(session, delivery, delivery == Delivery.SENT && !uplink.link.speechPending());
            tell = lost && !uplink.lostAudio; // the browser is told once
            if (tell) uplink.lostAudio = true;
        }
        if (tell) {
            log.warn("[VoiceWS] Audio dropped for session {}: the speech service is slow", id);
            sendToBrowser(session, Map.of("type", "error",
                    "message", "The speech service is slow: some of what was said was lost. Check the bill and say it again."));
        }
    }

    /**
     * An audio message as the browser sends it ({@code {"audio":{"data":"<base64 PCM>","sample_rate":16000}}}):
     * its data is text, and its rate, when given, a whole number of 8 to 48 kHz (as real microphones
     * run). Anything else is dropped here, whichever speech service is in use: a rate like 1 Hz
     * would make OpenAI's resampling (to 24 kHz) turn one message into a gigabyte.
     */
    private static boolean wellFormedAudio(JsonNode audio) {
        if (!audio.isObject() || !audio.path("data").isString()) return false;
        JsonNode rate = audio.get("sample_rate");
        if (rate == null || rate.isNull()) return true; // the speech service's own rate (16 kHz)
        return rate.isIntegralNumber() && rate.canConvertToInt()
                && rate.asInt() >= OpenAiSpeechStream.MIN_RATE && rate.asInt() <= OpenAiSpeechStream.MAX_RATE;
    }

    /**
     * A flush: the open utterance is closed, and the next words start the next one. Its final
     * parse waits for Sarvam's answer to the flush (see SarvamListener), or, if none comes in
     * time, uses what was heard and is unresolved; with no Sarvam connection nothing more can
     * come, so it's final (and unresolved) now. A flush held while Sarvam connects starts its
     * wait once it is sent. {@code silent}: sent when Sarvam had no speech still to transcribe.
     */
    private void closeUtterance(WebSocketSession session, Delivery delivery, boolean silent) {
        String id = session.getId();
        Utterances u = utterances.get(id);
        StringBuilder open = transcriptBuffers.get(id);
        if (u == null || open == null) return;
        synchronized (u) {
            if (u.ended) return;
            takeLateWindows(u);
            Closing closing = new Closing(u.open, open.toString());
            closing.silent = silent;
            open.setLength(0);
            u.open++;
            lastParsedTranscripts.remove(id); // the next utterance is matched afresh
            u.unfinished.addLast(closing);
            u.pending++;
            u.newest = closing;
            switch (delivery) {
                case SENT -> {
                    u.awaiting.addLast(closing);
                    startWait(session, u, closing);
                }
                case HELD -> {
                    closing.held = true;
                    u.awaiting.addLast(closing);
                }
                case NONE -> {
                    closing.resolved = true;
                    closing.unresolved = true;
                }
            }
            releaseFinals(session, u);
        }
    }

    /**
     * Whether a flush may close the open utterance: at most MAX_PENDING_UTTERANCES flushed ones
     * wait for their final at once, counted until it is out (waiting for the transcript, queued
     * for parsing, or being parsed). Past that the flush isn't passed on and makes nothing new to
     * wait for (no timer, nothing queued). Its number is still used up, since the browser counts
     * its flushes and waits for one final per flush: that utterance ends empty right after the
     * newest waiting one's final, and what was heard of it stays in the open utterance, so it goes
     * with the next flush. Call with the socket's Uplink locked.
     */
    private boolean takeFlush(WebSocketSession session) {
        Utterances u = utterances.get(session.getId());
        if (u == null) return false;
        synchronized (u) {
            if (u.ended) return false;
            if (u.pending < MAX_PENDING_UTTERANCES) return true;
            u.newest.merged++;
            u.open++;
            return false;
        }
    }

    /** Starts the wait for Sarvam's answer to a flush just sent. Call with {@code u} locked. */
    private void startWait(WebSocketSession session, Utterances u, Closing closing) {
        long wait = speech.answerWaitMs(!closing.text.isEmpty());
        closing.waitFrom = System.nanoTime();
        closing.timer = flushTimers.schedule(() -> noAnswer(session, u, closing), wait, TimeUnit.MILLISECONDS);
    }

    /** Sarvam is connected and the held flushes are sent: their waits start now. */
    private void startHeldWaits(WebSocketSession session) {
        Utterances u = utterances.get(session.getId());
        if (u == null) return;
        synchronized (u) {
            for (Closing closing : u.awaiting) {
                if (!closing.held) continue;
                closing.held = false;
                startWait(session, u, closing);
            }
        }
    }

    /** Sarvam couldn't be reached: the utterances whose flush was held get no answer, and end unresolved. */
    private void giveUpHeld(WebSocketSession session) {
        Utterances u = utterances.get(session.getId());
        if (u == null) return;
        synchronized (u) {
            u.awaiting.removeIf(closing -> {
                if (!closing.held) return false;
                closing.held = false;
                closing.resolved = true;
                closing.unresolved = true;
                return true;
            });
            releaseFinals(session, u);
        }
    }

    /**
     * Sarvam hasn't answered a flush in time.
     * <ul>
     *   <li>Its words came before the flush, and Sarvam doesn't answer every flush: Sarvam ended
     *       the utterance itself and has nothing more for it (measured live, 27 Oct 2026: when the
     *       words came first, no answer ever followed). It is whole, and out of line at once: the
     *       next transcript is the next utterance's.</li>
     *   <li>Nothing was heard of it, and Sarvam had no speech still to transcribe at its flush
     *       ({@link Closing#silent}: a beep, a cough): nothing was said, and nothing will come. It
     *       ends empty, not unresolved, and out of line at once too. Kept in line, it took the next
     *       phrase's words, which Sarvam sends just before that phrase's flush, for its late
     *       answer and dropped them, and the next flush ended unresolved in turn (31 Oct 2026).</li>
     *   <li>Otherwise it ends unresolved, with what was heard. It stays first in line for that
     *       answer a while longer (LATE_ANSWER_WAIT_MS), so when the answer does come it is
     *       recognised as this utterance's and dropped (see SarvamListener), never taken for the
     *       next utterance's words, which could land on another bill.</li>
     * </ul>
     */
    private void noAnswer(WebSocketSession session, Utterances u, Closing closing) {
        synchronized (u) {
            if (u.ended || closing.resolved) return; // its transcript came in meanwhile
            // Sends still queued: the service may not have had this utterance's audio when its
            // flush was judged silent, so it isn't known to be (a slow line, not a cough).
            if (closing.silent && sendsQueued(session)) closing.silent = false;
            boolean whole = (!closing.text.isEmpty() || closing.silent) && !speech.answersEveryFlush();
            long more = whole ? 0 : slowLineWait(session, closing);
            if (more > 0) {
                // The answer is late because the line is slow, not lost: keep waiting (it keeps
                // its place in line, so it can't be taken for later words or added twice), and
                // the page shows "still hearing" meanwhile.
                closing.timer = flushTimers.schedule(() -> noAnswer(session, u, closing), more, TimeUnit.MILLISECONDS);
                if (!closing.toldSlow) {
                    closing.toldSlow = true;
                    log.info("[VoiceWS] Transcript for utterance {} is late: the line is slow, still waiting", closing.id);
                    sendToBrowser(session, Map.of("type", "hearing", "utterance", closing.id));
                }
                return;
            }
            closing.resolved = true;
            if (whole) {
                closing.timer = null;
                u.awaiting.remove(closing);
            } else {
                closing.unresolved = true;
                closing.timer = flushTimers.schedule(() -> forgetLate(u, closing), LATE_ANSWER_WAIT_MS, TimeUnit.MILLISECONDS);
                log.info("[VoiceWS] No transcript for utterance {} in time: it ends unresolved", closing.id);
            }
            releaseFinals(session, u);
        }
    }

    /** Something sent to the speech service is still on its way (the line is behind). */
    private boolean sendsQueued(WebSocketSession session) {
        Uplink uplink = uplinks.get(session.getId());
        return uplink != null && uplink.queued.get() > 0;
    }

    /**
     * How much longer to wait for a flush's answer that is late because the line to the speech
     * service is slow (0: don't). Only while the service is connected and the wait hasn't reached
     * MAX_ANSWER_WAIT_MS. While sends to it are still queued (the flush itself may not be out
     * yet) the wait goes on a step at a time; once they're out, the service gets its usual wait
     * from then. A service that answers every flush (OpenAI) is waited for while connected: its
     * answer will come. Sarvam doesn't answer every flush, so with nothing queued its usual wait
     * stands. Call with the socket's Utterances locked.
     */
    private long slowLineWait(WebSocketSession session, Closing closing) {
        if (System.nanoTime() - closing.waitFrom >= TimeUnit.MILLISECONDS.toNanos(MAX_ANSWER_WAIT_MS)) return 0;
        String id = session.getId();
        Uplink uplink = uplinks.get(id);
        if (uplink == null || !sarvamConnections.containsKey(id)) return 0;
        if (uplink.queued.get() > 0) {
            closing.behind = true;
            return SLOW_LINE_STEP_MS;
        }
        if (closing.behind) {
            closing.behind = false; // caught up: the service now has it
            return speech.answerWaitMs(!closing.text.isEmpty());
        }
        return speech.answersEveryFlush() ? SLOW_LINE_STEP_MS : 0;
    }

    /**
     * A new flush: for a service that doesn't answer every flush (Sarvam), the utterances that
     * ended unresolved stop waiting for a late answer. What Sarvam sends from now on is the new
     * utterance's (its words, or its answer), never an older one's. Call with {@code u} locked.
     */
    private void takeLateWindows(Utterances u) {
        if (speech.answersEveryFlush()) return; // each late answer still comes, in turn
        u.awaiting.removeIf(closing -> {
            if (!closing.resolved) return false;
            if (closing.timer != null) closing.timer.cancel(false);
            return true;
        });
    }

    /** No late answer came: Sarvam's next transcript is no longer taken for this utterance's. */
    private void forgetLate(Utterances u, Closing closing) {
        synchronized (u) {
            u.awaiting.remove(closing);
        }
    }

    /**
     * Queues the final message of each utterance that is resolved and has every earlier one's
     * out already: finals go out in utterance order. Each still counts as pending (see takeFlush)
     * until its final is out. Call with {@code u} locked.
     */
    private void releaseFinals(WebSocketSession session, Utterances u) {
        if (u.ended) return;
        while (!u.unfinished.isEmpty() && u.unfinished.peekFirst().resolved) {
            Closing closing = u.unfinished.pollFirst();
            int utterance = closing.id;
            String text = closing.text.toString().trim();
            boolean unresolved = closing.unresolved;
            u.finals = u.finals
                    .thenRunAsync(() -> {
                        try {
                            sendFinal(session, u, utterance, text, unresolved);
                        } finally {
                            finalOut(session, u, closing);
                        }
                    }, parsing)
                    .exceptionally(e -> {
                        log.error("[VoiceWS] Final result failed: {}", e.getMessage());
                        return null;
                    });
        }
    }

    /**
     * An utterance's final is out: it no longer counts as pending, and the flushes merged into it
     * (see takeFlush) each end empty now, right after it. Their count is read in the same step as
     * the pending one goes, so a flush comes either before (merged here) or after (a new utterance,
     * whose final goes on the chain after this).
     */
    private void finalOut(WebSocketSession session, Utterances u, Closing closing) {
        int merged;
        synchronized (u) {
            u.pending--;
            merged = closing.merged;
        }
        for (int n = closing.id + 1; n <= closing.id + merged; n++) {
            synchronized (u) {
                if (u.ended) return;
            }
            sendToBrowser(session, utteranceEnd(n, false));
        }
    }

    /**
     * One utterance's final message: its parsed products, or that there was nothing to parse.
     * {@code unresolved}: Sarvam's answer didn't come in time, so words may be missing.
     */
    private void sendFinal(WebSocketSession session, Utterances u, int utterance, String text, boolean unresolved) {
        synchronized (u) {
            if (u.ended) return;
        }
        if (text.isEmpty()) {
            sendToBrowser(session, utteranceEnd(utterance, unresolved));
            return;
        }
        if (!stillAllowed(session)) return;
        Long shopId = sessionShopIds.get(session.getId());
        // Sizes only, never the words: a spoken order names customers and amounts.
        log.info("[VoiceWS] Parsing utterance {} ({} chars) for shop {}", utterance, text.length(), shopId);
        List<VoiceCommandResponse> responses;
        try {
            responses = parseWithLlmFallback(text, shopId);
        } catch (Exception e) {
            // The browser still learns the utterance is over, so it never waits for it.
            log.error("[VoiceWS] Parsing utterance {} failed: {}", utterance, e.getMessage());
            sendToBrowser(session, Map.of("type", "error", "message", "Couldn't understand \"" + text + "\""));
            sendToBrowser(session, utteranceEnd(utterance, unresolved));
            return;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", "result");
        result.put("text", text);
        result.put("products", responses);
        result.put("utterance", utterance);
        if (unresolved) result.put("unresolved", true);
        sendToBrowser(session, result);
    }

    private static Map<String, Object> utteranceEnd(int utterance, boolean unresolved) {
        return unresolved
                ? Map.of("type", "utterance_end", "utterance", utterance, "unresolved", true)
                : Map.of("type", "utterance_end", "utterance", utterance);
    }

    /**
     * Adds one transcript from Sarvam to an utterance's text. Each is normally the next stretch
     * of speech; one that repeats or extends the text so far replaces it instead of doubling it.
     */
    static void addTranscript(StringBuilder text, String transcript) {
        String next = transcript.trim();
        if (next.isEmpty()) return;
        String sofar = text.toString().trim();
        if (sofar.isEmpty() || next.startsWith(sofar)) {
            text.setLength(0);
            text.append(next);
        } else if (!sofar.equals(next) && !sofar.endsWith(" " + next)) {
            text.setLength(0);
            text.append(sofar).append(' ').append(next);
        }
        // A socket that never pauses (no flush) would grow one utterance without end.
        if (text.length() > MAX_UTTERANCE_CHARS) text.setLength(MAX_UTTERANCE_CHARS);
    }

    /**
     * Puts a transcript that is all of an utterance so far (OpenAI's) in place of its text. A
     * blank one leaves the text as it is: nothing more was heard.
     */
    static void setTranscript(StringBuilder text, String transcript) {
        String whole = transcript.trim();
        if (whole.isEmpty()) return;
        text.setLength(0);
        text.append(whole);
        if (text.length() > MAX_UTTERANCE_CHARS) text.setLength(MAX_UTTERANCE_CHARS);
    }

    /** {@link #setTranscript} for a whole transcript, else {@link #addTranscript}. */
    static void takeTranscript(StringBuilder text, String transcript, boolean whole) {
        if (whole) setTranscript(text, transcript);
        else addTranscript(text, transcript);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        log.info("[VoiceWS] Browser disconnected: session={}, status={}", session.getId(), status);
        // Under the uplink's lock: a handshake finishing now either sees the browser gone
        // (and closes its own connection), or its connection is closed here.
        Uplink uplink = uplinks.remove(session.getId());
        WebSocket sarvamWs;
        if (uplink != null) {
            synchronized (uplink) {
                uplink.letGo();
                sarvamWs = sarvamConnections.remove(session.getId());
            }
        } else {
            sarvamWs = sarvamConnections.remove(session.getId());
        }
        if (sarvamWs != null) {
            sarvamWs.sendClose(WebSocket.NORMAL_CLOSURE, "Browser disconnected");
        }
        Utterances u = utterances.remove(session.getId());
        if (u != null) {
            synchronized (u) {
                u.ended = true;
                for (Closing c : u.awaiting) {
                    if (c.timer != null) c.timer.cancel(false);
                }
                for (Closing c : u.unfinished) {
                    if (c.timer != null) c.timer.cancel(false);
                }
                u.awaiting.clear();
                u.unfinished.clear();
            }
        }
        ScheduledFuture<?> expiryClose = expiryCloses.remove(session.getId());
        if (expiryClose != null) expiryClose.cancel(false);
        Long shopId = sessionShopIds.remove(session.getId());
        Long userId = sessionUserIds.remove(session.getId());
        if (shopId != null) usage.closeVoice(userId); // it was let open (see afterConnectionEstablished)
        sessionSids.remove(session.getId());
        sessionIssuedAt.remove(session.getId());
        sessionExpiresAt.remove(session.getId());
        sessions.remove(session.getId());
        transcriptBuffers.remove(session.getId());
        lastParsedTranscripts.remove(session.getId());
    }

    /**
     * Active person who can open this firm right now and bill in it (shopId null = no firm chosen).
     * Voice is for Billing: BILLING_CREATE, as the REST voice endpoints need.
     */
    private boolean mayUse(AccessCache.UserAccess access, Long shopId) {
        if (access == null || shopId == null) return false;
        return access.active() && !access.isSuperAdmin()
                && access.firm(shopId)
                        .filter(f -> {
                            Set<Permission> may = RolePermissions.forRole(f.role());
                            return may.contains(Permission.BILLING_CREATE);
                        })
                        .map(f -> accessCache.isOpen(f, Instant.now())).orElse(false);
    }

    /** The person's firm when they can open exactly one, else null (never guess between firms). */
    private Long onlyOpenFirm(AccessCache.UserAccess access) {
        if (access == null) return null;
        List<AccessCache.FirmAccess> open = accessCache.openFirms(access, Instant.now());
        return open.size() == 1 ? open.get(0).shopId() : null;
    }

    /**
     * Re-checks a live session; closes it if the person lost access, or signed out (here,
     * on another address, or by changing their password), or its token expired, since it opened.
     */
    private boolean stillAllowed(WebSocketSession session) {
        if (expired(session)) return false;
        String id = session.getId();
        Long userId = sessionUserIds.get(id);
        AccessCache.UserAccess access = userId != null ? accessCache.get(userId) : null;
        if (revocations.isRevoked(sessionSids.get(id))
                || (access != null && !access.accepts(sessionIssuedAt.get(id)))) {
            closeSignedOut(session);
            return false;
        }
        if (mayUse(access, sessionShopIds.get(id))) return true;
        log.info("[VoiceWS] Access gone; closing session {}", id);
        try {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("No access to this firm"));
        } catch (Exception ignored) {
            // already closing
        }
        return false;
    }

    /** The socket's token has expired (it is then closed, as signed out). */
    private boolean expired(WebSocketSession session) {
        if (!isExpired(session.getId())) return false;
        closeSignedOut(session);
        return true;
    }

    /** Whether this socket's token has expired (a token without an expiry never does, as for REST). */
    private boolean isExpired(String id) {
        Instant expiresAt = sessionExpiresAt.get(id);
        return expiresAt != null && !Instant.now().isBefore(expiresAt);
    }

    private void closeSignedOut(WebSocketSession session) {
        log.info("[VoiceWS] Signed out; closing session {}", session.getId());
        try {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Signed out"));
        } catch (Exception ignored) {
            // already closing
        }
    }

    /** Someone's firms changed, or a session was signed out: re-check the live sessions it could affect. */
    @EventListener
    public void onAccessChanged(AccessChangedEvent event) {
        String p = event.payload();
        if (p != null && p.startsWith(SessionRevocations.PREFIX)) {
            // Announced only once the sign-out is committed: no need to ask SessionRevocations.
            String sid = p.substring(SessionRevocations.PREFIX.length());
            for (WebSocketSession session : sessions.values()) {
                if (sid.equals(sessionSids.get(session.getId()))) closeSignedOut(session);
            }
            return;
        }
        Long userId = p != null && p.startsWith("u:") ? JwtAuthFilter.parseId(p.substring(2)) : null;
        Long shopId = p != null && p.startsWith("s:") ? JwtAuthFilter.parseId(p.substring(2)) : null;
        for (WebSocketSession session : sessions.values()) {
            String id = session.getId();
            boolean affected = (userId == null && shopId == null)
                    || (userId != null && userId.equals(sessionUserIds.get(id)))
                    || (shopId != null && shopId.equals(sessionShopIds.get(id)));
            if (affected) stillAllowed(session);
        }
    }

    /**
     * Parses transcript using the AI model, falls back to regex parser if it fails (never when it
     * answers that nothing was ordered).
     * The LLM reads products, quantities and prices, never the action: that comes from the words
     * said (CommandParserService#llmAction), so "remove maggi" removes. An undo, a change of
     * quantity or price, or different actions in one breath go to the regex parser, which reads
     * the action of each part.
     */
    private List<VoiceCommandResponse> parseWithLlmFallback(String transcript, Long shopId) {
        String action = commandParserService.llmAction(transcript);
        if (action != null) {
            try {
                // An empty answer is trusted: the model heard no order (a song, chatter), and the
                // regex parser would only guess a product from those words.
                List<SarvamLlmParserService.ParsedItem> parsed = voiceLlm.parse(transcript, shopId);
                if (parsed.isEmpty() && "REMOVE".equals(action)) {
                    // "Hata do" said with a name the model didn't know (30 Nov 2026: "Parle-G hata do"
                    // heard as "Pale ji hata do"): a remove names something on the bill, so the rule
                    // parser's matched products are taken. An empty answer to anything else stays trusted.
                    List<VoiceCommandResponse> rules = commandParserService
                            .parseCommandWithAlternatives(transcript, null, shopId).stream()
                            .filter(r -> r.isMatched() && "REMOVE".equals(r.getAction())).toList();
                    if (!rules.isEmpty()) return rules;
                }
                return commandParserService.matchProducts(parsed, shopId, action);
            } catch (Exception e) {
                log.warn("[VoiceWS] {} LLM parsing failed, falling back to regex: {}", speech.name(), e.getMessage());
            }
        }
        return commandParserService.parseCommandWithAlternatives(transcript, null, shopId);
    }

    private void sendToBrowser(WebSocketSession session, Object data) {
        if (isExpired(session.getId())) return; // signed out: the socket is being closed
        try {
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(objectMapper.writeValueAsString(data)));
                }
            }
        } catch (Exception e) {
            log.error("[VoiceWS] Failed to send to browser: {}", e.getMessage());
        }
    }

    /** Every jwt cookie value sent with the handshake, in order. */
    private List<String> jwtCookies(WebSocketSession session) {
        List<String> values = new ArrayList<>();
        List<String> cookieHeaders = session.getHandshakeHeaders().get(HttpHeaders.COOKIE);
        if (cookieHeaders != null) {
            for (String header : cookieHeaders) {
                for (String cookie : header.split(";")) {
                    String trimmed = cookie.trim();
                    if (trimmed.startsWith(JwtCookies.NAME + "=")) {
                        values.add(trimmed.substring(JwtCookies.NAME.length() + 1));
                    }
                }
            }
        }
        return values;
    }

    /**
     * The host the page connected to: the handshake's Host header, as for every other
     * request (FirmHostResolver#resolve), else the handshake URL's host. Not the URL
     * first: with server.forward-headers-strategy=framework it's built from
     * X-Forwarded-Host, which a visitor can send.
     */
    private String handshakeHost(WebSocketSession session) {
        String host = session.getHandshakeHeaders().getFirst(HttpHeaders.HOST);
        if (StringUtils.hasText(host)) return host;
        URI uri = session.getUri();
        return uri != null ? uri.getHost() : null;
    }

    private String extractParam(String query, String name) {
        if (query == null) return null;
        for (String param : query.split("&")) {
            String[] kv = param.split("=", 2);
            if (kv.length == 2 && kv[0].equals(name)) {
                return kv[1];
            }
        }
        return null;
    }

    /**
     * Listener for the speech service's WebSocket connection (Sarvam's or OpenAI's; the name is
     * older). Its messages are read by the provider's link, which tells this what was heard.
     * Receives transcripts and forwards them to the browser session.
     */
    private class SarvamListener implements WebSocket.Listener, SpeechStream.Heard {

        private final WebSocketSession browserSession;
        private final StringBuilder messageBuffer = new StringBuilder();

        SarvamListener(WebSocketSession browserSession) {
            this.browserSession = browserSession;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            log.info("[VoiceWS/Sarvam] Connection opened");
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            messageBuffer.append(data);
            if (last) {
                String msg = messageBuffer.toString();
                messageBuffer.setLength(0);
                received(msg);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            log.info("[VoiceWS/Sarvam] Closed: {} {}", statusCode, reason);
            sarvamConnections.remove(browserSession.getId());
            // The service's reason stays in the log.
            sendToBrowser(browserSession, Map.of("type", "speech_closed"));
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            log.error("[VoiceWS/Sarvam] Error: {}", error.getMessage());
            sarvamConnections.remove(browserSession.getId());
            sendToBrowser(browserSession, Map.of("type", "error",
                    "message", "The speech service stopped. Please start voice again."));
        }

        /** One message from the speech service, read by the socket's link (gone with the browser). */
        private void received(String message) {
            Uplink uplink = uplinks.get(browserSession.getId());
            if (uplink != null) uplink.link.receive(message, this);
        }

        @Override
        public void transcript(String text, boolean whole) {
            onTranscript(text, whole);
        }

        /** The service reported an error (its link has logged what it said): the browser gets plain words, never the service's. */
        @Override
        public void error(String message) {
            sendToBrowser(browserSession, Map.of("type", "error",
                    "message", "The speech service had a problem. Check the bill, and say again anything missing."));
        }

        /**
         * A transcript from Sarvam. While a flushed utterance is waiting, Sarvam's next transcript
         * is its answer to that flush (it answers in order): the utterance gets it and is final.
         * The answer to one that already ended unresolved is late: it is dropped (the browser is
         * told), since that utterance's final is out and the bill may have moved on.
         * Otherwise it is more of the open utterance, which is matched by name for the live view.
         * {@code whole}: the transcript is all of the utterance so far (see SpeechStream.Heard).
         * Hindi in Devanagari (OpenAI's can be) is put in English letters first, as Sarvam writes it.
         */
        private void onTranscript(String transcript, boolean whole) {
            transcript = Hinglish.toRoman(transcript);
            String sessionId = browserSession.getId();
            Utterances u = utterances.get(sessionId);
            StringBuilder open = transcriptBuffers.get(sessionId);
            if (u == null || open == null) return;
            if (expired(browserSession)) return; // nothing is parsed or sent once the token has expired

            Closing answered = null;
            boolean late = false;
            int utterance;
            String text;
            synchronized (u) {
                if (u.ended) return;
                Closing first = u.awaiting.pollFirst();
                if (first != null && first.resolved) {
                    // Its wait ran out (see noAnswer): this is its late answer.
                    if (first.timer != null) first.timer.cancel(false);
                    if (transcript.isBlank()) return;
                    late = true;
                    utterance = first.id;
                    text = transcript.trim();
                } else if (first != null) {
                    answered = first;
                    if (answered.timer != null) answered.timer.cancel(false);
                    takeTranscript(answered.text, transcript, whole); // may add nothing: Sarvam had no more
                    answered.resolved = true;
                    utterance = answered.id;
                    text = answered.text.toString();
                } else {
                    if (transcript.isBlank()) return;
                    takeTranscript(open, transcript, whole);
                    utterance = u.open;
                    text = open.toString();
                }
            }

            if (late) {
                log.info("[VoiceWS] Late transcript for unresolved utterance {} dropped ({} chars)", utterance, text.length());
                sendToBrowser(browserSession, Map.of("type", "late_transcript", "text", text, "utterance", utterance));
                return;
            }

            // What has been heard of the utterance so far, for the live view.
            if (!transcript.isBlank()) {
                sendToBrowser(browserSession, Map.of("type", "transcript", "text", text, "utterance", utterance));
            }
            if (answered != null) {
                synchronized (u) {
                    releaseFinals(browserSession, u);
                }
                return;
            }

            // Interim: a fast name-only match (no quantity or price) while the utterance is spoken.
            // Its final parse fills in quantity and price once it's flushed.
            String lastParsed = lastParsedTranscripts.get(sessionId);
            if (text.equals(lastParsed) || !stillAllowed(browserSession)) return;
            lastParsedTranscripts.put(sessionId, text);
            Long shopId = sessionShopIds.get(sessionId);
            interim.execute(() -> {
                try {
                    List<VoiceCommandResponse> responses = commandParserService.interimMatch(text, shopId);
                    if (responses.isEmpty()) return;
                    synchronized (u) {
                        // Never after the utterance's flush: its final result may already be out.
                        if (u.ended || u.open != utterance) return;
                        sendToBrowser(browserSession, Map.of(
                                "type", "interim_result",
                                "text", text,
                                "products", responses,
                                "utterance", utterance));
                    }
                    log.info("[VoiceWS] Sent interim_result (name only) for utterance {}", utterance);
                } catch (Exception e) {
                    log.warn("[VoiceWS] Interim match failed: {}", e.getMessage());
                }
            });
        }
    }
}
