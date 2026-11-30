/**
 * Which microphone audio the voice socket sends (useVoice). Only speech goes out, with a short
 * lead-in kept from just before it and a short hang-over after it, so a weak upload isn't filled
 * with silence and the first and last sounds of a word aren't clipped. Pure, so it can be checked
 * on its own.
 */

/** One captured stretch of 16 kHz PCM and how long it lasts. */
export interface AudioChunk {
  data: ArrayBuffer;
  ms: number;
}

/** Kept from before speech starts and sent ahead of it (the detector notices speech a little late). */
export const PRE_ROLL_MS = 300;
/** Sent on after the utterance ends (its flush, or a sound too short to be speech). */
export const HANG_OVER_MS = 300;

/**
 * Whether a chunk captured at `now` is sent: while an utterance is open (`speaking`: speech heard
 * and not flushed yet, which already takes in the pause before the flush), and for `hangMs` after
 * the last time one was.
 */
export function gateOpen(speaking: boolean, now: number, lastSpeakingAt: number, hangMs = HANG_OVER_MS): boolean {
  return speaking || (lastSpeakingAt > 0 && now - lastSpeakingAt < hangMs);
}

/**
 * The pre-roll with `chunk` added: the oldest chunks go while what is left still covers `keepMs`.
 * Returns a new array; the one passed in is left as it is.
 */
export function pushPreRoll(preRoll: AudioChunk[], chunk: AudioChunk, keepMs = PRE_ROLL_MS): AudioChunk[] {
  const next = [...preRoll, chunk];
  let total = next.reduce((sum, c) => sum + c.ms, 0);
  while (next.length > 1 && total - next[0].ms >= keepMs) {
    total -= next[0].ms;
    next.shift();
  }
  return next;
}

/** What is waiting to go out while the socket opens: at most about 6 s of audio, as the server holds. */
export const OUTBOX_MAX_BYTES = 192 * 1024;

/** Whether a message of `size` bytes still fits an outbox holding `held` bytes. */
export function fitsOutbox(held: number, size: number, max = OUTBOX_MAX_BYTES): boolean {
  return held + size <= max;
}
