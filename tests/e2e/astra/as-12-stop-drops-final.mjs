// AS-12: Stop Listening closes the voice socket 600 ms later whether or not the final result
// has arrived (useVoice.ts:388). The server parses on flush and may wait on the LLM (10 s
// timeout) before it sends `result`, so a final result slower than 600 ms is lost and the
// interim "quantity 1" line stays.
//
// Scenario: say "paanch maggi" -> the interim match pre-adds Maggi x1 -> click Stop -> the
// final result (the server parser's own answer for "paanch maggi": qty 5) is ready 1 s later.
//
// Correct behaviour asserted: the Maggi line ends at quantity 5.
import { createFirm, createProduct, launch, shot, verdict, run, sleep, until } from '../lib.mjs';
import { openBilling, startVoice, parse, interimItem } from './common.mjs';

const ID = 'AS-12';
const FINAL_DELAY_MS = 1000;

await run(ID, async () => {
  const f = await createFirm('as12');
  const maggi = await createProduct(f.owner, 'Maggi 70g', 14, 200);
  const final = await parse(f.owner, 'paanch maggi'); // [{ADD, Maggi, quantity 5}]

  const browser = await launch({ voice: true });
  try {
    const { page, voice } = await openBilling(browser, f, { waitFor: /Maggi 70g/ });
    const sock = await startVoice(page, voice);
    voice.send(sock, { type: 'interim_result', text: 'paanch maggi', products: [interimItem(maggi, 'paanch maggi')] });
    const qty = page.getByLabel('Quantity for Maggi 70g');
    await until(async () => (await qty.count()) > 0, 5000, 'interim line');
    const afterInterim = await qty.inputValue();

    const tStop = Date.now();
    await page.getByRole('button', { name: 'Stop Listening' }).click();
    await sleep(FINAL_DELAY_MS);
    const socketClosedBeforeFinal = sock.closed;
    const closedAfterMs = sock.closeInfo ? sock.closeInfo.at - tStop : null;
    // The server's final result, 1 s after the stop (only delivered if the socket is still open).
    let delivered = false;
    if (!sock.closed) {
      voice.send(sock, { type: 'result', text: 'paanch maggi', products: final });
      delivered = true;
    }
    await sleep(1000);
    const afterFinal = await qty.inputValue();
    await shot(page, 'as-12-stop-drops-final');

    const correct = afterFinal === '5';
    verdict(ID, correct,
      correct
        ? `Maggi went to ${afterFinal} after a final result ${FINAL_DELAY_MS} ms after Stop.`
        : `After Stop the page closed the voice socket ${closedAfterMs} ms later, so the final result (qty 5) ready ${FINAL_DELAY_MS} ms after Stop never arrived; Maggi stayed at ${afterFinal} (interim). Expected 5.`,
      {
        serverFinalParse: final, afterInterim, socketClosedByPageAfterMs: closedAfterMs,
        socketClosedBeforeFinal, finalDelivered: delivered, flushesSent: sock.flushes, afterFinal, expected: '5',
      });
  } finally {
    await browser.close();
  }
});
