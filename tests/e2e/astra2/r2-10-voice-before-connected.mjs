// R2-10 (client half): voice capture starts before the server's speech connection is ready.
// The server sends {type:'connected'} only once its upstream Sarvam socket is open
// (VoiceStreamHandler.java:254-257), and until then it drops every audio frame with a log line
// (VoiceStreamHandler.java:296-297). The client starts the microphone pipeline and shows
// "Listening... speak now" in ws.onopen (useVoice.ts:354-364), and only logs `connected`
// (useVoice.ts:406-407).
//
// Scenario: /ws/voice is mocked (page.routeWebSocket) like the real server, but the upstream
// handshake takes 1.5 s: `connected` is sent 1.5 s after the socket opens. The fake
// microphone produces audio from the start.
//
// Correct behaviour asserted: no audio frame reaches the socket before `connected` (capture
// waits for readiness, or audio is buffered and sent after it). The UI state is recorded too.
import { createFirm, createProduct, launch, shot, verdict, run, sleep, until, WEB, signIn } from '../lib.mjs';

const ID = 'R2-10';
const UPSTREAM_DELAY_MS = 1500;

await run(ID, async () => {
  const f = await createFirm('r210');
  await createProduct(f.owner, 'Maggi 70g', 14, 200);

  const browser = await launch({ voice: true });
  try {
    const ctx = await browser.newContext({ timezoneId: 'Asia/Kolkata', locale: 'en-IN', viewport: { width: 1440, height: 900 } });
    await ctx.grantPermissions(['microphone'], { origin: WEB });
    const page = await ctx.newPage();
    const consoleLines = [];
    page.on('console', (m) => { if (m.text().startsWith('[Voice]')) consoleLines.push({ at: Date.now(), text: m.text() }); });

    // The mocked server: `connected` only after the (slow) upstream handshake.
    const sockets = [];
    await page.routeWebSocket(/\/ws\/voice/, (ws) => {
      const e = { ws, openedAt: Date.now(), connectedAt: null, frames: [], closed: false };
      sockets.push(e);
      ws.onMessage((m) => {
        try {
          const j = JSON.parse(m);
          if (j.audio) e.frames.push({ at: Date.now(), beforeConnected: e.connectedAt === null });
        } catch { /* ignore */ }
      });
      ws.onClose((code, reason) => { e.closed = true; ws.close({ code, reason }).catch(() => {}); });
      setTimeout(() => {
        if (e.closed) return;
        e.connectedAt = Date.now();
        ws.send(JSON.stringify({ type: 'connected' }));
      }, UPSTREAM_DELAY_MS);
    });

    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/billing');
    await page.getByRole('button', { name: /Maggi 70g/ }).first().waitFor();

    await page.getByRole('button', { name: 'Voice billing' }).click();
    await until(() => sockets.length > 0, 10000, 'voice socket');
    const sock = sockets[0];
    // When does the page tell the user to speak?
    const status = page.getByRole('status').filter({ hasText: /Listening\.\.\. speak now/ });
    await status.waitFor({ timeout: 10000 });
    const listeningShownAfterOpenMs = Date.now() - sock.openedAt;
    await shot(page, 'r2-10-listening-before-connected');
    await until(() => sock.connectedAt !== null, 5000, 'connected sent');
    await sleep(1500);

    const before = sock.frames.filter((x) => x.beforeConnected);
    const after = sock.frames.filter((x) => !x.beforeConnected);
    const firstFrameMs = sock.frames.length ? sock.frames[0].at - sock.openedAt : null;
    const connectedLog = consoleLines.find((l) => /Sarvam connected/.test(l.text));
    const wsLog = consoleLines.find((l) => /WebSocket connected/.test(l.text));

    if (sock.frames.length === 0) {
      verdict(ID, null, 'The fake microphone sent no audio frames at all, so the timing could not be observed.', { listeningShownAfterOpenMs });
      return;
    }
    const correct = before.length === 0;
    verdict(ID, correct,
      correct
        ? `No audio was sent before \`connected\` (${UPSTREAM_DELAY_MS} ms after open); first frame ${firstFrameMs} ms after open.`
        : `The server sent \`connected\` ${UPSTREAM_DELAY_MS} ms after the socket opened, but the page showed "Listening... speak now" ${listeningShownAfterOpenMs} ms after open and sent ${before.length} audio frame(s) (first at ${firstFrameMs} ms) before \`connected\`; the real server drops those (no upstream yet). \`connected\` itself only logged "${connectedLog?.text ?? '(none)'}". Expected: no audio before \`connected\` (or buffered and sent after it).`,
      {
        upstreamDelayMs: UPSTREAM_DELAY_MS,
        listeningShownAfterOpenMs,
        framesBeforeConnected: before.length,
        framesAfterConnected: after.length,
        firstFrameAfterOpenMs: firstFrameMs,
        framesBeforeConnected_msAfterOpen: before.map((x) => x.at - sock.openedAt),
        clientConsole: { onopen: wsLog?.text, onConnected: connectedLog?.text, connectedLogAfterOpenMs: connectedLog ? connectedLog.at - sock.openedAt : null },
      });
  } finally {
    await browser.close();
  }
});
