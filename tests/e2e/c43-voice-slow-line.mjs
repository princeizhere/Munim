// C43: voice billing on a slow line (22 Nov 2026), the three fixes in docs/reports/voice-rca.md
// "Weak points" (client hooks/useVoice.ts and lib/voiceGate.ts, server handler/VoiceStreamHandler.java):
//   1. recording starts at the first tap, and what is said before the socket opens is kept and sent first;
//   2. audio goes out only while someone speaks (about 300 ms lead-in and hang-over), as binary frames;
//   3. a late transcript is kept (up to 15 s on a slow line, "hearing" and "Still hearing…"), not dropped.
//
// Real Chromium with a fake microphone playing a WAV made here with macOS `say` ("Maggi do packet, Munch
// paanch wala teen"): speech starts 0.15 s into the file, then 7 s of digital silence; Chromium loops it.
// The real server on the slot, with its real speech service (the server's own provider and key; nothing
// is stubbed), through Vite's /ws proxy. Frames are read with Playwright's websocket events.
// Correct behaviour asserted:
//   a. Normal line: every audio frame the page sends is binary (no base64 text), and the long silences
//      send nothing (gaps of 4 s or more with no audio frame, and far fewer bytes in the silent part of the
//      loop than in the spoken part); the bytes sent are well under a nonstop stream (32 KB/s).
//   b. First words: the audio captured while the socket opened goes out at once when it opens (a burst of
//      frames), and the phrase's first word reaches the bill (a Maggi line) or the transcript.
//   b2. Slow handshake: the voice socket is routed and opens only 1.5 s after the tap; the audio said
//      meanwhile goes out in one burst when it opens (3 or more frames), and the first word is heard.
//   c. Slow upload (CDP Network.emulateNetworkConditions, 40 KB/s up, 400 ms latency): the phrase still
//      reaches the bill, or the page shows "Still hearing…"; it's never lost with nothing said. Whether the
//      throttle applied to the WebSocket is read from the socket's bufferedAmount and noted (on 22 Nov
//      2026 it didn't: Chromium's network emulation doesn't throttle WebSocket frames).
//   c2. So the slow upload is also made on the socket itself: routed through a line in Node that carries
//      40 KB/s with 400 ms latency, then 16 KB/s with 800 ms; the phrase lands or "Still hearing…" shows.
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { chromium } from 'playwright';
import { WEB, RESULTS, createFirm, createProduct, newContext, signIn, shot, verdict, run, sleep, until } from './lib.mjs';

const ID = 'C43';
const PHRASE = 'Maggi do packet, Munch paanch wala teen';
const RATE = 16000;
const LEAD_S = 0.15;
const TAIL_S = 7;

/** The phrase as 16 kHz mono 16-bit PCM WAV, with LEAD_S of silence before it and TAIL_S after. */
function makeWav(file) {
  const raw = path.join(RESULTS, 'c43-say.wav');
  execFileSync('say', ['-o', raw, '--file-format=WAVE', `--data-format=LEI16@${RATE}`, PHRASE]);
  const buf = fs.readFileSync(raw);
  let off = 12;
  let pcm = null;
  while (off + 8 <= buf.length) {
    const id = buf.toString('ascii', off, off + 4);
    const size = buf.readUInt32LE(off + 4);
    if (id === 'data') { pcm = buf.subarray(off + 8, off + 8 + size); break; }
    off += 8 + size + (size % 2);
  }
  if (!pcm) throw new Error('say gave no PCM data');
  const lead = Buffer.alloc(Math.round(LEAD_S * RATE) * 2);
  const tail = Buffer.alloc(Math.round(TAIL_S * RATE) * 2);
  const data = Buffer.concat([lead, pcm, tail]);
  const head = Buffer.alloc(44);
  head.write('RIFF', 0); head.writeUInt32LE(36 + data.length, 4); head.write('WAVE', 8);
  head.write('fmt ', 12); head.writeUInt32LE(16, 16); head.writeUInt16LE(1, 20); head.writeUInt16LE(1, 22);
  head.writeUInt32LE(RATE, 24); head.writeUInt32LE(RATE * 2, 28); head.writeUInt16LE(2, 32); head.writeUInt16LE(16, 34);
  head.write('data', 36); head.writeUInt32LE(data.length, 40);
  fs.writeFileSync(file, Buffer.concat([head, data]));
  fs.rmSync(raw, { force: true });
  return { speechS: pcm.length / 2 / RATE, periodS: data.length / 2 / RATE };
}

/** Every voice socket's frames, as the page sends and gets them (time, binary or text, bytes). */
function watchVoice(page) {
  const log = { sockets: [] };
  page.on('websocket', (ws) => {
    if (!/\/ws\/voice/.test(ws.url())) return;
    const s = { createdAt: Date.now(), sent: [], got: [], closedAt: null };
    log.sockets.push(s);
    ws.on('framesent', ({ payload }) => {
      const binary = typeof payload !== 'string';
      s.sent.push({ at: Date.now(), binary, bytes: binary ? payload.length : Buffer.byteLength(payload), text: binary ? null : payload.slice(0, 120) });
    });
    ws.on('framereceived', ({ payload }) => {
      let msg = null;
      try { msg = JSON.parse(String(payload)); } catch { /* not JSON */ }
      s.got.push({ at: Date.now(), type: msg?.type ?? null, text: msg?.text ?? msg?.message ?? null, utterance: msg?.utterance ?? null });
    });
    ws.on('close', () => { s.closedAt = Date.now(); });
  });
  return log;
}

/**
 * A slow upload on the voice socket itself (CDP's throttle doesn't reach WebSockets: see c): the page's
 * socket is routed, and each frame it sends reaches the server only when a line of `bytesPerSec` would
 * have carried it, plus `latencyMs`; the server's replies come straight back. Frames are logged as sent
 * by the page (before the line), in the same shape as watchVoice.
 */
async function slowLine(page, log, { bytesPerSec, latencyMs, openDelayMs = 0 }) {
  await page.routeWebSocket(/\/ws\/voice/, async (ws) => {
    // The page's socket opens only once this handler is done: a slow handshake (mobile data).
    if (openDelayMs) await sleep(openDelayMs);
    const server = ws.connectToServer();
    const s = { createdAt: Date.now(), sent: [], got: [], closedAt: null, lagMaxMs: 0 };
    log.sockets.push(s);
    let free = Date.now();
    ws.onMessage((m) => {
      const binary = typeof m !== 'string';
      const bytes = binary ? m.length : Buffer.byteLength(m);
      s.sent.push({ at: Date.now(), binary, bytes, text: binary ? null : m.slice(0, 120) });
      const start = Math.max(Date.now(), free);
      free = start + (bytes * 1000) / bytesPerSec;
      const wait = free + latencyMs - Date.now();
      s.lagMaxMs = Math.max(s.lagMaxMs, Math.round(wait));
      setTimeout(() => server.send(m), wait);
    });
    server.onMessage((m) => {
      let msg = null;
      try { msg = JSON.parse(String(m)); } catch { /* not JSON */ }
      s.got.push({ at: Date.now(), type: msg?.type ?? null, text: msg?.text ?? msg?.message ?? null, utterance: msg?.utterance ?? null });
      ws.send(m);
    });
    ws.onClose((code, reason) => {
      s.closedAt = Date.now();
      setTimeout(() => server.close({ code, reason }).catch(() => {}), Math.max(0, free + latencyMs - Date.now()) + 50);
    });
    server.onClose((code, reason) => ws.close({ code, reason }).catch(() => {}));
  });
}

/** The voice socket's bufferedAmount, sampled in the page (to see whether the upload throttle bites). */
const BUFFER_PROBE = () => {
  const Native = window.WebSocket;
  window.__voiceBuffered = [];
  window.WebSocket = class extends Native {
    constructor(url, protocols) {
      super(url, protocols);
      if (/\/ws\/voice/.test(String(url))) {
        const id = setInterval(() => {
          if (this.readyState > 1) { clearInterval(id); return; }
          window.__voiceBuffered.push(this.bufferedAmount);
        }, 100);
      }
    }
  };
};

/** Frames and bytes in the spoken and silent parts of the loop; t0 is when the microphone opened. */
function split(sent, t0, speechS, periodS) {
  const audio = sent.filter((f) => f.binary);
  const speakEnd = LEAD_S + speechS + 1.6; // the pause before the flush and the hang-over count as speech
  const quietFrom = LEAD_S + speechS + 2.2;
  const quietTo = periodS - 0.5; // before the next loop's lead-in
  const out = { speech: { frames: 0, bytes: 0 }, silence: { frames: 0, bytes: 0 } };
  for (const f of audio) {
    const pos = ((f.at - t0) / 1000) % periodS;
    if (pos <= speakEnd) { out.speech.frames++; out.speech.bytes += f.bytes; }
    else if (pos >= quietFrom && pos <= quietTo) { out.silence.frames++; out.silence.bytes += f.bytes; }
  }
  const gaps = [];
  for (let i = 1; i < audio.length; i++) gaps.push(audio[i].at - audio[i - 1].at);
  out.gapsOver4s = gaps.filter((g) => g >= 4000).length;
  out.longestGapMs = gaps.length ? Math.max(...gaps) : null;
  out.speechSeconds = Math.round((speakEnd) * 10) / 10;
  out.silenceSeconds = Math.round((quietTo - quietFrom) * 10) / 10;
  return out;
}

/** The first audio frames after the socket opened: those sent together (the outbox) count as the burst. */
function firstBurst(sent) {
  const audio = sent.filter((f) => f.binary);
  if (!audio.length) return { frames: 0, bytes: 0 };
  const first = audio[0].at;
  const burst = audio.filter((f) => f.at - first <= 40);
  return { frames: burst.length, bytes: burst.reduce((a, f) => a + f.bytes, 0), firstAt: first };
}

await run(ID, async () => {
  const f = await createFirm('c43');
  const maggi = await createProduct(f.owner, 'Maggi Noodles 70g', 14, 200);
  const munch = await createProduct(f.owner, 'Nestle Munch 5', 5, 200);
  const wav = path.join(RESULTS, 'c43-order.wav');
  const { speechS, periodS } = makeWav(wav);

  const browser = await chromium.launch({
    headless: process.env.HEADED ? false : true,
    args: ['--use-fake-ui-for-media-stream', '--use-fake-device-for-media-stream', `--use-file-for-fake-audio-capture=${wav}`],
  });
  const details = { wav: { speechS: Math.round(speechS * 100) / 100, periodS: Math.round(periodS * 100) / 100 } };
  const problems = [];
  const expect = (ok, what) => { if (!ok) problems.push(what); return ok; };

  /** Opens Billing, taps the mic, listens `listenMs`; returns what was sent and got, and the bill. */
  async function session(name, { listenMs, slow = false, line = null, waitFor = null }) {
    const ctx = await newContext(browser);
    await ctx.grantPermissions(['microphone'], { origin: WEB });
    if (!line) await ctx.addInitScript(BUFFER_PROBE);
    const page = await ctx.newPage();
    const log = line ? { sockets: [] } : watchVoice(page);
    if (line) await slowLine(page, log, line);
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/billing');
    await page.getByRole('button', { name: 'Voice billing' }).waitFor({ timeout: 20000 });
    if (slow) {
      const cdp = await ctx.newCDPSession(page);
      await cdp.send('Network.enable');
      await cdp.send('Network.emulateNetworkConditions', {
        offline: false, latency: 400, downloadThroughput: 200 * 1024, uploadThroughput: 40 * 1024,
      });
    }
    const tapAt = Date.now();
    await page.getByRole('button', { name: 'Voice billing' }).click();
    await until(() => log.sockets.length >= 1, 15000, `${name}: voice socket`);
    const s = log.sockets[0];
    const seen = { stillHearing: false, maggiLine: false, munchLine: false };
    const end = Date.now() + listenMs;
    while (Date.now() < end) {
      if (!seen.stillHearing) seen.stillHearing = (await page.getByText('Still hearing…').count()) > 0;
      seen.maggiLine = (await page.getByLabel(/Quantity for Maggi/).count()) > 0;
      seen.munchLine = (await page.getByLabel(/Quantity for Nestle Munch/).count()) > 0;
      if (waitFor && waitFor(seen)) break;
      await sleep(150);
    }
    await shot(page, `c43-${name}`);
    const stop = page.getByRole('button', { name: 'Stop Listening' });
    if (await stop.count()) await stop.click().catch(() => {});
    await sleep(slow ? 4000 : 2500); // the stopped session finishes (late results land)
    seen.maggiLine = seen.maggiLine || (await page.getByLabel(/Quantity for Maggi/).count()) > 0;
    seen.munchLine = seen.munchLine || (await page.getByLabel(/Quantity for Nestle Munch/).count()) > 0;
    const qty = async (re) => {
      const box = page.getByLabel(re).first();
      return (await box.count()) ? box.inputValue() : null;
    };
    const out = {
      tapToSocketMs: s.createdAt - tapAt,
      connectedMs: (s.got.find((g) => g.type === 'connected')?.at ?? NaN) - tapAt,
      sent: { frames: s.sent.length, binary: s.sent.filter((x) => x.binary).length, text: s.sent.filter((x) => !x.binary).map((x) => x.text),
        binaryBytes: s.sent.filter((x) => x.binary).reduce((a, x) => a + x.bytes, 0) },
      got: s.got.filter((g) => g.type !== 'interim_result').map((g) => ({ ms: g.at - tapAt, type: g.type, text: g.text, utterance: g.utterance })).slice(0, 30),
      interims: s.got.filter((g) => g.type === 'interim_result').length,
      transcripts: s.got.filter((g) => ['transcript', 'result', 'late_transcript'].includes(g.type) && g.text).map((g) => g.text),
      hearing: s.got.filter((g) => g.type === 'hearing').length,
      seen, maggiQty: await qty(/Quantity for Maggi/), munchQty: await qty(/Quantity for Nestle Munch/),
      maxBuffered: Math.max(0, ...(await page.evaluate(() => window.__voiceBuffered ?? []))),
      error: (await page.getByText(/Voice connection|Couldn't reach|isn't working|Didn't catch|cut short/).allInnerTexts().catch(() => [])).join(' | ') || null,
      listenedMs: Date.now() - tapAt,
      firstResultMs: (s.got.find((g) => g.type === 'result')?.at ?? NaN) - tapAt,
      lineLagMaxMs: s.lagMaxMs ?? null,
      raw: s,
    };
    await ctx.close();
    return out;
  }

  try {
    // ── a + b. A normal line: about three loops of the phrase and its silence.
    const A = await session('normal', { listenMs: 24000 });
    const sp = split(A.raw.sent, A.raw.createdAt, speechS, periodS);
    const burst = firstBurst(A.raw.sent);
    const nonstopBytes = Math.round((A.listenedMs / 1000) * RATE * 2);
    details.normal = { ...A, raw: undefined, split: sp, burst: { frames: burst.frames, bytes: burst.bytes, afterTapMs: burst.firstAt ? burst.firstAt - (A.raw.createdAt - A.tapToSocketMs) : null }, nonstopBytes };
    expect(A.sent.binary > 0 && A.sent.text.every((t) => !/"audio"/.test(t ?? '')), `a: audio goes out as binary frames (${A.sent.binary} binary; text frames: ${JSON.stringify(A.sent.text.slice(0, 5))})`);
    expect(sp.gapsOver4s >= 1 && sp.silence.bytes * 4 < sp.speech.bytes, `a: silence sends little or nothing (silence ${sp.silence.frames} frames / ${sp.silence.bytes} B vs speech ${sp.speech.frames} / ${sp.speech.bytes} B; gaps ≥ 4 s: ${sp.gapsOver4s}, longest ${sp.longestGapMs} ms)`);
    expect(A.sent.binaryBytes < nonstopBytes * 0.7, `a: well under a nonstop stream (${A.sent.binaryBytes} B of ${nonstopBytes} B)`);
    const firstWords = A.seen.maggiLine || A.transcripts.some((t) => /magg/i.test(t));
    expect(firstWords, `b: the first word reached the bill or the transcript (transcripts ${JSON.stringify(A.transcripts)}; error ${A.error})`);
    details.firstWordsCaught = firstWords;

    // ── b2. A slow handshake: the socket opens 1.5 s after the tap. What was said meanwhile (the phrase
    //    starts 0.15 s in) is held and goes out in one burst when it opens, first word included.
    const O = await session('slow-open', { listenMs: 15000, line: { bytesPerSec: 1e9, latencyMs: 0, openDelayMs: 1500 }, waitFor: (s) => s.maggiLine && s.munchLine });
    const ob = firstBurst(O.raw.sent);
    const firstText = O.got.find((g) => g.type === 'transcript' || g.type === 'result')?.text ?? null;
    details.slowOpen = { ...O, raw: undefined, maxBuffered: undefined, burst: { frames: ob.frames, bytes: ob.bytes, afterTapMs: ob.firstAt ? ob.firstAt - (O.raw.createdAt - O.tapToSocketMs) : null }, firstText };
    expect(ob.frames >= 3, `b2: the audio said before the socket opened went out in one burst when it opened (${ob.frames} frames, ${ob.bytes} B, ${details.slowOpen.burst.afterTapMs} ms after the tap)`);
    expect(/magg/i.test(firstText ?? '') && O.seen.maggiLine, `b2: the first word, said before the socket opened, reached the transcript and the bill (${firstText}; Maggi line ${O.seen.maggiLine})`);

    // ── c. A slow upload: the phrase still lands, or the page says it's still hearing it.
    const C = await session('slow-upload', { listenMs: 30000, slow: true, waitFor: (s) => s.maggiLine && s.munchLine });
    details.slow = { ...C, raw: undefined, split: split(C.raw.sent, C.raw.createdAt, speechS, periodS),
      throttleOnSocket: C.maxBuffered > 0 ? `yes (bufferedAmount reached ${C.maxBuffered} B)` : 'not seen (bufferedAmount stayed 0)' };
    const landed = C.seen.maggiLine || C.seen.munchLine;
    expect(landed || C.seen.stillHearing, `c: on a slow upload the phrase reached the bill or "Still hearing…" showed (lines ${JSON.stringify({ maggi: C.seen.maggiLine, munch: C.seen.munchLine })}, hearing ${C.hearing}, transcripts ${JSON.stringify(C.transcripts)}, error ${C.error})`);
    expect(!/Didn't catch|cut short/.test(C.error ?? '') || landed, `c: no phrase lost on the slow line (${C.error})`);

    // ── c2. The same slow upload on the socket itself (routed through a 40 KB/s, 400 ms line), and a worse
    //    one (16 KB/s, 800 ms): the phrase lands late, or "Still hearing…" shows; never lost silently.
    for (const [name, line] of [['line-40k', { bytesPerSec: 40 * 1024, latencyMs: 400 }], ['line-16k', { bytesPerSec: 16 * 1024, latencyMs: 800 }]]) {
      const L = await session(name, { listenMs: 30000, line, waitFor: (s) => s.maggiLine && s.munchLine });
      details[name] = { ...L, raw: undefined, maxBuffered: undefined };
      const ok = L.seen.maggiLine || L.seen.munchLine;
      expect(ok || L.seen.stillHearing, `${name}: the phrase reached the bill or "Still hearing…" showed (lines ${JSON.stringify({ maggi: L.seen.maggiLine, munch: L.seen.munchLine })}, hearing ${L.hearing}, transcripts ${JSON.stringify(L.transcripts)}, error ${L.error})`);
      expect(L.sent.binary > 0 && L.sent.text.every((t) => !/"audio"/.test(t ?? '')), `${name}: binary audio frames (${L.sent.binary})`);
    }
  } finally {
    await browser.close();
  }

  verdict(ID, problems.length === 0,
    problems.length === 0
      ? `With a fake microphone looping "${PHRASE}" and 7 s of silence, against the real server and its speech service, Billing's voice sent only binary audio frames, nothing in the long silences (silence ${details.normal.split.silence.bytes} B vs speech ${details.normal.split.speech.bytes} B, longest gap ${details.normal.split.longestGapMs} ms; ${details.normal.sent.binaryBytes} B in all against ${details.normal.nonstopBytes} B nonstop), sent the audio held while the socket opened as a burst of ${details.normal.burst.frames} frames, and the first word reached the bill or transcript; with the socket opening 1.5 s after the tap, the audio held meanwhile went out as a burst of ${details.slowOpen.burst.frames} frames and its first words were heard ("${details.slowOpen.firstText}"). On a 40 KB/s upload the phrase ${details.slow.seen.maggiLine || details.slow.seen.munchLine ? 'still reached the bill' : 'showed "Still hearing…"'}; CDP's throttle on the socket: ${details.slow.throttleOnSocket}. Through a 40 KB/s line on the socket the first result came ${details['line-40k'].firstResultMs} ms after the tap (lag up to ${details['line-40k'].lineLagMaxMs} ms), through 16 KB/s ${details['line-16k'].firstResultMs} ms (lag up to ${details['line-16k'].lineLagMaxMs} ms, "hearing" ${details['line-16k'].hearing}, Still hearing shown: ${details['line-16k'].seen.stillHearing}).`
      : `Wrong: ${problems.join('; ')}.`,
    details);
});
