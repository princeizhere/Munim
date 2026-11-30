// B5-3: the voice session isn't guarded.
//  (a) Double-clicking "Start Listening" opens two microphone streams and two sockets; both
//      deliver results, so the cart quantity doubles.
//  (b) Stop, then Start again within 600 ms: the stale cleanup timer kills the NEW session.
//
// Correct behaviour asserted:
//  (a) one double-click => one open voice socket, and one spoken "Parle-G" => quantity 1.
//  (b) after Stop + quick Start, the new socket stays open and the panel keeps listening.
import {
  WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, mockVoice, voiceItem, until, sleep,
} from './lib.mjs';

const ID = 'B5-3';

async function openBilling(browser, f) {
  const ctx = await newContext(browser);
  await ctx.grantPermissions(['microphone'], { origin: WEB });
  const page = await ctx.newPage();
  const voice = await mockVoice(page);
  await signIn(page, f.email, f.password);
  await page.goto(WEB + '/billing');
  await page.getByRole('button', { name: /Parle-G 100g/ }).waitFor();
  return { ctx, page, voice };
}

await run(ID, async () => {
  const f = await createFirm('b53');
  const parle = await createProduct(f.owner, 'Parle-G 100g', 10, 200);

  const browser = await launch({ voice: true });
  try {
    // ── (a) double-click Start ──────────────────────────────────────────────
    const A = await openBilling(browser, f);
    await A.page.getByRole('button', { name: 'Voice billing' }).click();
    await until(() => A.voice.sockets.length >= 1, 10000, 'first socket');
    await A.page.getByRole('button', { name: 'Stop Listening' }).click();
    await sleep(1200); // past the 600 ms stop delay: the first session is fully closed
    const openBefore = A.voice.open().length;
    const countBefore = A.voice.sockets.length;
    await A.page.getByRole('button', { name: 'Start Listening' }).dblclick();
    await sleep(1500);
    const newSockets = A.voice.sockets.slice(countBefore);
    const openAfterDbl = newSockets.filter((s) => !s.closed);
    // The server streams each socket's microphone audio to its own speech session, so every
    // open socket delivers the result of the same utterance ("ek Parle-G").
    const item = voiceItem(parle, { quantity: 1, spoken: 'ek parle g' });
    for (const s of openAfterDbl) {
      A.voice.send(s, { type: 'result', text: 'ek parle g', products: [item] });
      await sleep(400);
    }
    await sleep(500);
    const qtyInput = A.page.getByLabel('Quantity for Parle-G 100g');
    const qtyA = (await qtyInput.count()) ? await qtyInput.inputValue() : '(no line)';
    await shot(A.page, 'b5-3a-double-start');
    await A.ctx.close();

    // ── (b) stop, then start again within 600 ms ────────────────────────────
    const B = await openBilling(browser, f);
    await B.page.getByRole('button', { name: 'Voice billing' }).click();
    await until(() => B.voice.sockets.length >= 1, 10000, 'session 1 socket');
    await B.page.getByRole('button', { name: 'Stop Listening' }).waitFor();
    await sleep(500);
    const first = B.voice.sockets[0];
    const tStop = Date.now();
    await B.page.getByRole('button', { name: 'Stop Listening' }).click();
    await B.page.getByRole('button', { name: 'Start Listening' }).click();
    const restartAfterMs = Date.now() - tStop;
    await until(() => B.voice.sockets.length >= 2, 5000, 'session 2 socket');
    const second = B.voice.sockets[1];
    const s1FramesAtRestart = first.audioFrames;
    await sleep(1500);
    const s1FramesLater = first.audioFrames;
    const stillListening = await B.page.getByRole('button', { name: 'Stop Listening' }).count() > 0;
    const errorText = (await B.page.getByText(/Voice connection (lost|error)/).allInnerTexts()).join(' | ');
    await shot(B.page, 'b5-3b-stop-start-killed');
    await B.ctx.close();

    const aCorrect = openAfterDbl.length <= 1 && qtyA === '1';
    const bCorrect = !second.closed && stillListening;
    const details = {
      a_doubleClickStart: {
        openSocketsBefore: openBefore,
        socketsOpenedByDoubleClick: newSockets.length,
        stillOpenAfter1500ms: openAfterDbl.length,
        parleQtyAfterOneUtterance: qtyA,
        expectedQty: '1',
      },
      b_stopThenStart: {
        restartClickedAfterMs: restartAfterMs,
        session2SocketClosedByPage: second.closed,
        session2ClosedAfterMsFromStop: second.closeInfo ? second.closeInfo.at - tStop : null,
        session1SocketStillOpen: !first.closed,
        session1AudioFramesSentAfterRestart: s1FramesLater - s1FramesAtRestart,
        panelStillListening: stillListening,
        errorShown: errorText || null,
      },
    };
    const correct = aCorrect && bCorrect;
    verdict(ID, correct,
      correct
        ? 'One socket per start and a quick restart survives.'
        : [
          !aCorrect && `(a) one double-click opened ${newSockets.length} voice sockets (both stayed open) and one utterance put Parle-G at qty ${qtyA}`,
          !bCorrect && `(b) Start ${restartAfterMs} ms after Stop: the new socket was closed by the page ~${details.b_stopThenStart.session2ClosedAfterMsFromStop} ms after Stop, panel stopped listening${errorText ? ` ("${errorText}")` : ''}`,
        ].filter(Boolean).join('; '),
      details);
  } finally {
    await browser.close();
  }
});
