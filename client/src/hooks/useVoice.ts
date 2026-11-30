import { useState, useRef, useCallback, useEffect } from 'react';
import type { VoiceCommandResponse } from '../services/voiceApi';
import { wsUrl } from '../lib/apiOrigin';
import { selectedShopId } from '../lib/activeFirm';
import { gateOpen, pushPreRoll, fitsOutbox, type AudioChunk } from '../lib/voiceGate';

/**
 * idle: off. connecting: (no longer set: the microphone is captured from the first tap, and the
 * server holds the audio while its speech service connects; kept for the pages that check it.)
 * listening: the microphone is on. finishing: stopped, and what was said is still
 * getting its final result (the microphone is off; a new session may already be starting).
 */
export type VoiceStatus = 'idle' | 'connecting' | 'listening' | 'finishing';

export interface CommandHistoryEntry {
  /** Unique for the page's life: a new session never reuses one. */
  id: number;
  /** The utterance this is the final result of (see utteranceKey). */
  utterance: string;
  transcript: string;
  responses: VoiceCommandResponse[];
  status: 'processing' | 'success' | 'error';
  error?: string;
}

// --- Voice-activity / end-of-speech tuning ---
const SILENCE_DURATION = 800;   // ms of trailing silence before we finalize a command
// The voiced part (speech start to its last voiced frame, not the trailing silence) must last
// at least this long: anything shorter (a click, a cough, a beep) is no speech and sends no flush.
const MIN_SPEECH_MS = 300;
const MAX_SPEECH_MS = 12000;    // safety: force a flush if someone speaks this long without pausing
// The voice panel beeps for each result (VoicePanel, 300 ms at most): the level is not judged
// for this long after a result, which also covers the speaker's and the microphone's delay.
const BEEP_GUARD_MS = 600;
// Adaptive threshold: we LEARN the room's noise floor instead of hardcoding it, so the
// flush still fires in a noisy shop (the old fixed 0.015 only worked in a quiet room).
const NOISE_FLOOR_MIN = 0.004;  // floor never drops below this
const NOISE_FLOOR_MAX = 0.15;   // …or rises above this
const SPEAK_FACTOR = 2.5;       // "speaking" when level > noiseFloor * this
const ABS_SPEAK_MIN = 0.012;    // …and above this absolute minimum
/**
 * After Stop, the longest wait for the final results of what was said (the server's parse can take
 * 10 s). Starts again whenever the server says it's still hearing a phrase on a slow line.
 */
const STOP_WAIT_MS = 8000;
/** The microphone's audio as sent: 16 kHz, so 16 samples a millisecond. */
const TARGET_RATE = 16000;
/** Shown while the server waits for a phrase's late transcript (`hearing`). */
const STILL_HEARING = 'Still hearing…';
/** The longest wait for the server's speech service to be ready (`connected`) before giving up. */
const CONNECT_WAIT_MS = 10000;

/**
 * One voice socket's utterances. The server numbers them 1, 2, … by the flushes it receives:
 * the n-th flush closes utterance n, and every closed utterance gets exactly one final message
 * (`result`, or `utterance_end` when nothing was heard), in order. Each message carries its
 * utterance number; one without (an older server) gets the number it must have: an interim
 * belongs to the open utterance, a final to the oldest one not yet final.
 */
interface Utterances {
  session: number;
  /** Flushes sent: the utterances up to this one are closed. */
  flushes: number;
  /** The highest utterance the server has reported words for. */
  heard: number;
  /** The highest utterance whose final message has come (every earlier one's has too). */
  final: number;
  /** Utterances up to this one were dropped with the bill they were said for (discardPending). */
  dropped: number;
}

const settledUpTo = (t: Utterances) => Math.max(t.final, t.dropped);
/** Utterances heard or closed whose final result is still to come. */
const pendingCount = (t: Utterances) => Math.max(0, Math.max(t.flushes, t.heard) - settledUpTo(t));
/** The server has reported words for the utterance that is still open (not flushed yet). */
const openHasWords = (t: Utterances) => t.heard > Math.max(t.flushes, settledUpTo(t));

/** Names an utterance uniquely across sessions (their numbers restart on every socket). */
export const utteranceKey = (session: number, n: number) => `${session}:${n}`;

/** One voice socket and its utterances. */
interface Conn {
  ws: WebSocket;
  t: Utterances;
  /** Once stopped with results still due: gives up waiting for them. */
  timer: ReturnType<typeof setTimeout> | null;
  /**
   * The server said `connected`: its speech service is ready. Audio is captured and sent before
   * that too: the server holds it (a few seconds' worth) and passes it on, in order, once ready.
   */
  ready: boolean;
  /** What was sent while the socket was still opening, in order (OUTBOX_MAX_BYTES); goes out on open. */
  outbox: (ArrayBuffer | string)[];
  outboxBytes: number;
}

/** Sends on the socket, or keeps it for when the socket opens; false if it can't go (closed, or too much kept). */
function sendOrKeep(conn: Conn, data: ArrayBuffer | string): boolean {
  if (conn.ws.readyState === WebSocket.OPEN) {
    conn.ws.send(data);
    return true;
  }
  if (conn.ws.readyState !== WebSocket.CONNECTING) return false;
  const size = typeof data === 'string' ? data.length : data.byteLength;
  if (!fitsOutbox(conn.outboxBytes, size)) return false;
  conn.outbox.push(data);
  conn.outboxBytes += size;
  return true;
}

function closeSocket(ws: WebSocket) {
  try {
    if (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING) ws.close();
  } catch { /* already closing */ }
}

export interface UseVoiceOptions {
  /**
   * Some of what was said didn't reach the bill (Stop gave up waiting for a final result, or the
   * speech service didn't finish a phrase in time). `message` is the note set as `error` too: the
   * page shows it once, where it will be seen.
   */
  onUnfinished?: (message: string) => void;
  /** What the spoken items go into, for the notes (Take Order: 'order'). */
  target?: 'bill' | 'order';
}

export function useVoice({ onUnfinished, target = 'bill' }: UseVoiceOptions = {}) {
  const [status, setStatus] = useState<VoiceStatus>('idle');
  /**
   * The microphone's level (0-1), taken once per frame. A ref, not state: a render per frame
   * would redraw the whole page 60 times a second while listening; the voice panel's meter
   * reads it on its own (VoicePanel).
   */
  const audioLevelRef = useRef(0);
  const [interimTranscript, setInterimTranscript] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [commandHistory, setCommandHistory] = useState<CommandHistoryEntry[]>([]);
  const [liveResults, setLiveResults] = useState<VoiceCommandResponse[]>([]);
  /** The utterance liveResults belong to. */
  const [liveUtterance, setLiveUtterance] = useState<string | null>(null);
  /** Utterances said (in any session still open) whose final result is still to come. */
  const [pending, setPending] = useState(0);

  const stoppedRef = useRef(true);
  /** Never reset: entry ids stay unique across sessions. */
  const commandIdRef = useRef(0);
  const streamRef = useRef<MediaStream | null>(null);
  const audioCtxRef = useRef<AudioContext | null>(null);
  const analyserRef = useRef<AnalyserNode | null>(null);
  const processorRef = useRef<ScriptProcessorNode | null>(null);
  const animFrameRef = useRef<number>(0);
  /** The session starting or listening now. */
  const connRef = useRef<Conn | null>(null);
  /**
   * Stopped sessions still waiting for the final results of what was said. Their sockets
   * stay open (the microphone is off) until those come or STOP_WAIT_MS passes; a new
   * session can start meanwhile.
   */
  const finishingRef = useRef<Set<Conn>>(new Set());
  /** Goes up on every start: a start still waiting for the microphone gives up when it has changed. */
  const sessionRef = useRef(0);
  /** The utterance the live view (interimTranscript, liveResults) shows. */
  const liveRef = useRef<{ session: number; n: number } | null>(null);
  const onUnfinishedRef = useRef(onUnfinished);
  const targetRef = useRef(target);
  useEffect(() => {
    onUnfinishedRef.current = onUnfinished;
    targetRef.current = target;
  }, [onUnfinished, target]);

  // Silence / VAD state
  const silenceStartRef = useRef<number>(0);
  const isSpeakingRef = useRef(false);
  const speechStartRef = useRef<number>(0);
  const hasFlushedRef = useRef(false);
  const noiseFloorRef = useRef<number>(0.01); // adapts to the room
  /** Audio kept from just before speech starts (voiceGate). */
  const preRollRef = useRef<AudioChunk[]>([]);
  /** When the last chunk captured during an utterance was (voiceGate's hang-over); 0: none yet. */
  const lastSpeakingAtRef = useRef(0);
  /** Until this time the panel's result beep may be playing: the level is not judged (BEEP_GUARD_MS). */
  const beepGuardUntilRef = useRef<number>(0);

  /** Microphone and audio graph off; sockets are left as they are. */
  const stopAudio = useCallback(() => {
    cancelAnimationFrame(animFrameRef.current);

    if (processorRef.current) {
      processorRef.current.onaudioprocess = null;
      processorRef.current.disconnect();
      processorRef.current = null;
    }

    if (streamRef.current) {
      streamRef.current.getTracks().forEach(t => t.stop());
      streamRef.current = null;
    }

    if (audioCtxRef.current) {
      try { audioCtxRef.current.close(); } catch { /* already closed */ }
      audioCtxRef.current = null;
    }

    analyserRef.current = null;
    audioLevelRef.current = 0;
  }, []);

  /** The current session's socket and the microphone go, at once (no waiting for results). */
  const closeLive = useCallback(() => {
    const conn = connRef.current;
    connRef.current = null;
    if (conn) closeSocket(conn.ws);
    stopAudio();
  }, [stopAudio]);

  const clearLive = useCallback(() => {
    liveRef.current = null;
    setLiveResults([]);
    setLiveUtterance(null);
    setInterimTranscript('');
  }, []);

  /** A stopped session is done; `unfinished`: some of what was said never got its final result. */
  const endFinishing = useCallback((conn: Conn, unfinished: boolean) => {
    if (!finishingRef.current.delete(conn)) return;
    if (conn.timer) clearTimeout(conn.timer);
    closeSocket(conn.ws);
    if (liveRef.current?.session === conn.t.session) clearLive();
    if (unfinished) {
      const message = `Didn't catch the last words. Check the ${targetRef.current} or say them again.`;
      setError(message);
      onUnfinishedRef.current?.(message);
    }
  }, [clearLive]);

  /** Publishes the pending count and status; a stopped session with nothing left to wait for ends. */
  const syncPending = useCallback(() => {
    let n = 0;
    for (const conn of [...finishingRef.current]) {
      const p = pendingCount(conn.t);
      if (p === 0) endFinishing(conn, false);
      else n += p;
    }
    if (connRef.current) n += pendingCount(connRef.current.t);
    setPending(n);
    // A session starting or listening sets its own status.
    if (stoppedRef.current) setStatus(finishingRef.current.size > 0 ? 'finishing' : 'idle');
  }, [endFinishing]);

  /** Closes the socket's open utterance: the server finishes it and answers with its final result. */
  const flush = useCallback((conn: Conn, reason: string) => {
    if (conn === connRef.current) {
      hasFlushedRef.current = true;
      isSpeakingRef.current = false;
      silenceStartRef.current = 0;
    }
    // While the socket opens the flush waits with the audio before it, and goes out after it.
    if (sendOrKeep(conn, JSON.stringify({ type: 'flush' }))) {
      conn.t.flushes += 1;
      console.log(`[Voice] Sent flush (${reason})`);
    }
  }, []);

  /** Watches the level for speech and pauses (each pause flushes the utterance), once per frame. */
  const startMonitor = useCallback(() => {
    const flushLive = (reason: string) => {
      if (!connRef.current) return;
      flush(connRef.current, reason);
      syncPending();
    };
    const tick = () => {
      const analyser = analyserRef.current;
      if (!analyser || stoppedRef.current) return;

      const data = new Uint8Array(analyser.fftSize);
      analyser.getByteTimeDomainData(data);

      // RMS level of this frame
      let sum = 0;
      for (let i = 0; i < data.length; i++) {
        const v = (data[i] - 128) / 128;
        sum += v * v;
      }
      const rms = Math.sqrt(sum / data.length);
      audioLevelRef.current = Math.min(1, rms * 5);

      const now = Date.now();

      // The panel's own result beep is no speech: while it may be playing, the level is only
      // shown, neither judged nor learned as the room's noise.
      if (now < beepGuardUntilRef.current) {
        animFrameRef.current = requestAnimationFrame(tick);
        return;
      }

      // Learn the room's noise floor: track DOWN to new lows quickly (catches pauses),
      // and creep UP slowly so sustained background noise is learned too — without a
      // brief speech spike dragging the floor up. Then derive a dynamic threshold.
      // This is what lets the flush fire reliably in both quiet and noisy rooms,
      // unlike the old fixed 0.015.
      if (rms < noiseFloorRef.current) {
        noiseFloorRef.current = noiseFloorRef.current * 0.7 + rms * 0.3;
      } else {
        noiseFloorRef.current = noiseFloorRef.current * 0.995 + rms * 0.005;
      }
      noiseFloorRef.current = Math.min(NOISE_FLOOR_MAX, Math.max(NOISE_FLOOR_MIN, noiseFloorRef.current));
      const speakThreshold = Math.max(ABS_SPEAK_MIN, noiseFloorRef.current * SPEAK_FACTOR);

      if (rms > speakThreshold) {
        // Speaking
        if (!isSpeakingRef.current) {
          isSpeakingRef.current = true;
          speechStartRef.current = now;
          hasFlushedRef.current = false;
        }
        silenceStartRef.current = 0;

        // Safety net: a very long continuous utterance still gets finalized.
        if (!hasFlushedRef.current && now - speechStartRef.current > MAX_SPEECH_MS) {
          flushLive('max-speech');
        }
      } else if (isSpeakingRef.current && !hasFlushedRef.current) {
        // Was speaking, now below threshold → start/continue the silence timer
        if (silenceStartRef.current === 0) {
          silenceStartRef.current = now;
        } else if (now - silenceStartRef.current > SILENCE_DURATION) {
          // Only the voiced part counts: from speech start to where this silence began.
          if (silenceStartRef.current - speechStartRef.current >= MIN_SPEECH_MS) {
            flushLive('silence');
          } else {
            // Too short to be speech: forgotten, so it sends no flush and the next words
            // start their own timing.
            isSpeakingRef.current = false;
            silenceStartRef.current = 0;
          }
        }
      }

      animFrameRef.current = requestAnimationFrame(tick);
    };
    animFrameRef.current = requestAnimationFrame(tick);
  }, [flush, syncPending]);

  const startListening = useCallback(async () => {
    // One session at a time: a second click (or a double-click) while one is
    // starting or listening does nothing, so there is never a second microphone
    // stream or socket delivering the same words twice. (A stopped session still
    // finishing has no microphone; it goes on in the background.)
    if (!stoppedRef.current) return;
    if (connRef.current || streamRef.current) closeLive();
    const session = ++sessionRef.current;

    setError(null);
    setCommandHistory([]);
    clearLive();
    audioLevelRef.current = 0;
    stoppedRef.current = false;
    noiseFloorRef.current = 0.01;
    isSpeakingRef.current = false;
    hasFlushedRef.current = false;
    silenceStartRef.current = 0;
    preRollRef.current = [];
    lastSpeakingAtRef.current = 0;

    try {
      // Ask the browser to clean up the mic input — huge accuracy win in noisy rooms
      // and the main reason capture quality differed across machines before.
      const stream = await navigator.mediaDevices.getUserMedia({
        audio: {
          echoCancellation: true,
          noiseSuppression: true,
          autoGainControl: true,
          channelCount: 1,
          sampleRate: 16000,
        },
      });
      // Stopped, started again, or the page left (a firm switch) while the browser
      // was asking for the microphone: let it go straight away.
      if (stoppedRef.current || session !== sessionRef.current) {
        stream.getTracks().forEach(t => t.stop());
        return;
      }
      streamRef.current = stream;

      // Try to capture natively at 16 kHz so no resampling is needed at all.
      // If the browser won't honour the requested rate we fall back and resample.
      let audioCtx: AudioContext;
      try {
        audioCtx = new AudioContext({ sampleRate: 16000 });
      } catch {
        audioCtx = new AudioContext();
      }
      const source = audioCtx.createMediaStreamSource(stream);

      // Analyser for level display + voice-activity detection
      const analyser = audioCtx.createAnalyser();
      analyser.fftSize = 2048;
      source.connect(analyser);

      // ScriptProcessor for PCM capture (4096 samples per callback)
      const processor = audioCtx.createScriptProcessor(4096, 1, 1);
      const nativeSampleRate = audioCtx.sampleRate;
      const targetSampleRate = TARGET_RATE;

      audioCtxRef.current = audioCtx;
      analyserRef.current = analyser;
      processorRef.current = processor;

      console.log(`[Voice] AudioContext sampleRate=${nativeSampleRate} (target ${targetSampleRate})`);

      // Open the voice WebSocket. By default it goes through the page's own origin
      // (Vite proxies /ws → :8080 locally; a reverse proxy does it in production), so
      // the HttpOnly `jwt` cookie is sent for auth. With VITE_API_URL set it goes
      // straight to the API domain instead.
      // The firm this page works in: the server checks the person may use it.
      const shopId = selectedShopId();
      const ws = new WebSocket(wsUrl('/ws/voice' + (shopId != null ? `?shopId=${shopId}` : '')));
      const conn: Conn = {
        ws, t: { session, flushes: 0, heard: 0, final: 0, dropped: 0 }, timer: null, ready: false, outbox: [], outboxBytes: 0,
      };
      connRef.current = conn;
      const t = conn.t;
      /** This socket is still in use: listening, or stopped and finishing. */
      const inUse = () => connRef.current === conn || finishingRef.current.has(conn);

      /** This start failed before the speech service was ready: it ends, and says why. */
      const failStart = (message: string) => {
        if (connRef.current !== conn || conn.ready || stoppedRef.current) return;
        setError(message);
        stoppedRef.current = true;
        closeLive();
        clearLive();
        syncPending();
      };

      // Each handler answers only for a socket still in use: a late event from an
      // earlier socket must never touch the session after it.
      ws.onopen = () => {
        if (!inUse()) return;
        console.log('[Voice] WebSocket connected');
        // What was said while the socket opened goes first, in order (the server holds it
        // until its speech service is ready). A stopped session still sends it, to finish.
        for (const data of conn.outbox) ws.send(data);
        conn.outbox = [];
        conn.outboxBytes = 0;
        if (connRef.current !== conn || stoppedRef.current) return;
        setTimeout(() => failStart("Couldn't reach the speech service. Please try again."), CONNECT_WAIT_MS);
      };

      /** The server's speech service is ready (the microphone has been captured since the tap). */
      const onReady = () => {
        if (connRef.current !== conn || stoppedRef.current || conn.ready) return;
        conn.ready = true;
      };

      // Record from the first tap: what is said while the server connects to its speech
      // service is sent at once and held there, not lost (docs/reports/voice-rca.md).
      source.connect(processor);
      processor.connect(audioCtx.destination);
      startMonitor();
      setStatus('listening');

      ws.onmessage = (event) => {
        if (!inUse()) return;
        try {
          const msg = JSON.parse(event.data);
          const numbered = typeof msg.utterance === 'number' ? (msg.utterance as number) : null;

          if (msg.type === 'transcript' || msg.type === 'interim_result') {
            const n = numbered ?? Math.max(t.flushes, settledUpTo(t)) + 1; // unnumbered: the open one
            // Already final, or dropped with a cleared bill: a late match must change nothing.
            if (n <= settledUpTo(t)) return;
            t.heard = Math.max(t.heard, n);
            liveRef.current = { session, n };
            setInterimTranscript(msg.text || '');
            if (msg.type === 'interim_result') {
              // Real-time parsed products — shown (and pre-added) before the final result
              setLiveResults(msg.products || []);
              setLiveUtterance(utteranceKey(session, n));
            }
          } else if (msg.type === 'result' || msg.type === 'utterance_end') {
            const n = numbered ?? t.final + 1; // unnumbered: the oldest one not yet final
            if (n <= t.final) return; // already had it
            t.final = n;
            if (msg.type === 'result' && n > t.dropped) {
              // Final confirmed result of utterance n. The panel beeps for it: the detector
              // ignores that beep.
              beepGuardUntilRef.current = Date.now() + BEEP_GUARD_MS;
              const id = ++commandIdRef.current;
              setCommandHistory(prev => [...prev, {
                id,
                utterance: utteranceKey(session, n),
                transcript: msg.text || '',
                responses: msg.products || [],
                status: 'success' as const,
              }]);
            }
            // The speech service didn't finish utterance n in time: the final has only what was
            // heard by then (perhaps nothing). Its words, if they come later, are never added.
            if (msg.unresolved === true && n > t.dropped) {
              const message = msg.type === 'result'
                ? `Some words may be cut short. Check the ${targetRef.current} or say them again.`
                : `Didn't catch a phrase in time. Check the ${targetRef.current} or say it again.`;
              setError(message);
              onUnfinishedRef.current?.(message);
            }
            // The live view moves on once what it shows is final.
            const live = liveRef.current;
            if (live && live.session === session && live.n <= n) clearLive();
          } else if (msg.type === 'hearing') {
            // Its transcript is late (a slow line): the server still waits for it, so the live
            // view says so, and a stopped session waits on for it too.
            if (numbered != null && numbered > settledUpTo(t)) {
              const live = liveRef.current;
              if (!live || live.session !== session || live.n <= numbered) {
                liveRef.current = { session, n: numbered };
                setInterimTranscript(STILL_HEARING);
              }
              if (conn.timer && finishingRef.current.has(conn)) {
                clearTimeout(conn.timer);
                conn.timer = setTimeout(() => {
                  endFinishing(conn, true);
                  syncPending();
                }, STOP_WAIT_MS);
              }
            }
          } else if (msg.type === 'late_transcript') {
            // Words for an utterance that already ended unresolved: never added, since the bill
            // may have moved on. Only said, unless that bill was cleared meanwhile.
            if (numbered != null && numbered > t.dropped && msg.text) {
              setError(`Heard "${msg.text}" too late, so it wasn't added. Say it again if it's needed.`);
            }
          } else if (msg.type === 'error') {
            console.error('[Voice] Server error:', msg.message);
            // Before the speech service is ready (it couldn't be reached), the start has failed.
            if (!conn.ready && connRef.current === conn) failStart(msg.message || 'Voice service error');
            else setError(msg.message || 'Voice service error');
          } else if (msg.type === 'connected') {
            console.log('[Voice] Connected');
            onReady();
          }
        } catch (e) {
          console.error('[Voice] Failed to parse WS message:', e);
        } finally {
          syncPending();
        }
      };

      ws.onerror = (e) => {
        if (connRef.current !== conn) return;
        console.error('[Voice] WebSocket error:', e);
        setError('Voice connection error. Please try again.');
      };

      ws.onclose = (e) => {
        console.log('[Voice] WebSocket closed:', e.code, e.reason);
        if (finishingRef.current.has(conn)) {
          // Closed while finishing: whatever hasn't come by now won't.
          endFinishing(conn, pendingCount(t) > 0);
          syncPending();
          return;
        }
        if (connRef.current !== conn) return;
        if (!stoppedRef.current) {
          // Unexpected close. 1013 (try again later): too many voice sessions are open (everyone's, or
          // this person's), and the reason says which.
          setError(e.code === 1013 && e.reason ? e.reason : 'Voice connection lost. Click mic to restart.');
          stoppedRef.current = true;
          closeLive();
          clearLive();
          syncPending();
        }
      };

      // PCM capture: resample → Float32→Int16 → raw bytes → send, only around speech (voiceGate)
      processor.onaudioprocess = (e) => {
        if (stoppedRef.current || connRef.current !== conn) return;
        if (ws.readyState !== WebSocket.OPEN && ws.readyState !== WebSocket.CONNECTING) return;

        const inputData = e.inputBuffer.getChannelData(0);

        // Resample from nativeSampleRate to 16 kHz by AVERAGING each window
        // (a simple anti-alias box filter) instead of dropping samples — avoids the
        // aliasing that garbled speech on non-48 kHz machines. When the context is
        // already 16 kHz (ratio == 1) this is a no-op pass-through.
        const ratio = nativeSampleRate / targetSampleRate;
        const outputLength = Math.max(1, Math.floor(inputData.length / ratio));
        const int16Data = new Int16Array(outputLength);

        for (let i = 0; i < outputLength; i++) {
          const start = Math.floor(i * ratio);
          const end = Math.min(inputData.length, Math.floor((i + 1) * ratio));
          let acc = 0;
          let count = 0;
          for (let j = start; j < end; j++) {
            acc += inputData[j];
            count++;
          }
          let sample = count > 0 ? acc / count : inputData[start] || 0;
          sample = Math.max(-1, Math.min(1, sample));
          int16Data[i] = sample < 0 ? sample * 0x8000 : sample * 0x7FFF;
        }

        // Sent as raw bytes (a quarter smaller than base64 text), and only while an utterance is
        // open, with a lead-in kept from before it and a short hang-over after it: silence isn't
        // sent, so a weak upload isn't filled with it. The pause before each flush is inside the
        // utterance, so the speech service still gets the trailing silence it finishes a phrase on.
        const chunk: AudioChunk = { data: int16Data.buffer, ms: outputLength / (targetSampleRate / 1000) };
        const speaking = isSpeakingRef.current && !hasFlushedRef.current;
        const now = performance.now();
        if (speaking) lastSpeakingAtRef.current = now;
        if (!gateOpen(speaking, now, lastSpeakingAtRef.current)) {
          preRollRef.current = pushPreRoll(preRollRef.current, chunk);
          return;
        }
        const out = [...preRollRef.current, chunk];
        preRollRef.current = [];
        for (const c of out) sendOrKeep(conn, c.data);
      };

    } catch (err: unknown) {
      // A start that was already replaced or stopped leaves the current session alone.
      if (session !== sessionRef.current || stoppedRef.current) return;
      if ((err as { name?: string } | null)?.name === 'NotAllowedError') {
        setError('Microphone access denied. Please allow microphone access.');
      } else {
        setError("Couldn't use the microphone.");
      }
      stoppedRef.current = true;
      // Whatever had started (the microphone, the audio graph) is released.
      closeLive();
      syncPending();
    }
  }, [startMonitor, closeLive, clearLive, endFinishing, syncPending]);

  /**
   * Stop: the microphone goes off at once. What was being said is flushed, and the socket
   * stays open ("finishing") until every utterance has its final result, for at most
   * STOP_WAIT_MS; after that the bill keeps what was heard and the person is told a phrase
   * wasn't finished. A new session can start meanwhile.
   */
  const stopListening = useCallback(() => {
    // Not listening (or starting): nothing to stop. A stopped session finishing goes on.
    if (stoppedRef.current) return;
    stoppedRef.current = true;
    const wasSpeaking = isSpeakingRef.current && !hasFlushedRef.current;
    stopAudio();

    const conn = connRef.current;
    connRef.current = null;
    // Still opening counts too: what was said is kept and goes out once it opens.
    if (conn && (conn.ws.readyState === WebSocket.OPEN || conn.ws.readyState === WebSocket.CONNECTING)) {
      // Close the utterance being spoken, so the server finishes it too.
      if (wasSpeaking || openHasWords(conn.t)) flush(conn, 'stop');
      if (pendingCount(conn.t) > 0) {
        finishingRef.current.add(conn);
        conn.timer = setTimeout(() => {
          endFinishing(conn, true);
          syncPending();
        }, STOP_WAIT_MS);
      } else {
        closeSocket(conn.ws);
      }
    } else if (conn) {
      closeSocket(conn.ws); // closing or closed already
    }
    if (!conn || !finishingRef.current.has(conn)) clearLive();
    syncPending();
  }, [clearLive, endFinishing, flush, stopAudio, syncPending]);

  /**
   * The bill was cleared or replaced: nothing said so far may reach the new one. Results not
   * in yet are dropped when they come, and the words being spoken are cut off (flushed) so the
   * next words start a fresh utterance. Returns the id of the last result already delivered:
   * the page drops those it hasn't applied yet.
   */
  const discardPending = useCallback((): number => {
    const drop = (t: Utterances) => {
      t.dropped = Math.max(t.flushes, t.heard, t.final, t.dropped);
    };
    const live = connRef.current;
    if (live) {
      const speaking = isSpeakingRef.current && !hasFlushedRef.current;
      if (!stoppedRef.current && (speaking || openHasWords(live.t))) flush(live, 'bill cleared');
      drop(live.t);
    }
    finishingRef.current.forEach(conn => drop(conn.t));
    clearLive();
    syncPending();
    return commandIdRef.current;
  }, [clearLive, flush, syncPending]);

  // Leaving the page (including a firm switch) closes every socket and stops the microphone.
  useEffect(() => {
    const finishing = finishingRef.current;
    return () => {
      stoppedRef.current = true;
      closeLive();
      finishing.forEach((conn) => {
        if (conn.timer) clearTimeout(conn.timer);
        closeSocket(conn.ws);
      });
      finishing.clear();
    };
  }, [closeLive]);

  const reset = useCallback(() => {
    setCommandHistory([]);
    setInterimTranscript('');
    setLiveResults([]);
    setLiveUtterance(null);
    audioLevelRef.current = 0;
    setError(null);
  }, []);

  return {
    status,
    audioLevelRef,
    interimTranscript,
    liveResults,
    liveUtterance,
    commandHistory,
    pending,
    error,
    startListening,
    stopListening,
    discardPending,
    reset,
  };
}
