// AS-13: an interim result that arrives after the final result of the same utterance adds
// one more unit to the finalized line. The server runs interim matching asynchronously
// (VoiceStreamHandler.java:480, CompletableFuture.runAsync) with no utterance id, and it
// forgets the last parsed transcript on flush (line 216), so the same words can be matched
// again after the final result. The page clears interimAddedRef on the final result
// (BillingPage.tsx:528), so the late interim passes the "already pre-added" check.
//
// Scenario: interim "paanch maggi" -> final result qty 5 -> the same interim, late -> Stop.
// The mocked server tags each message with its utterance number, as VoiceStreamHandler does
// since the fix (`utterance`, counted per socket): all three belong to utterance 1. Without
// that number nothing tells a late match of utterance 1 from the first match of utterance 2.
//
// Correct behaviour asserted: Maggi ends at 5.
import { createFirm, createProduct, launch, shot, verdict, run, sleep, until } from '../lib.mjs';
import { openBilling, startVoice, parse, interimItem } from './common.mjs';

const ID = 'AS-13';

await run(ID, async () => {
  const f = await createFirm('as13');
  const maggi = await createProduct(f.owner, 'Maggi 70g', 14, 200);
  const final = await parse(f.owner, 'paanch maggi');
  const interim = { type: 'interim_result', text: 'paanch maggi', products: [interimItem(maggi, 'paanch maggi')], utterance: 1 };

  const browser = await launch({ voice: true });
  try {
    const { page, voice } = await openBilling(browser, f, { waitFor: /Maggi 70g/ });
    const sock = await startVoice(page, voice);
    const qty = page.getByLabel('Quantity for Maggi 70g');

    voice.send(sock, interim);
    await until(async () => (await qty.count()) > 0, 5000, 'interim line');
    const afterInterim = await qty.inputValue();
    voice.send(sock, { type: 'result', text: 'paanch maggi', products: final, utterance: 1 });
    await until(async () => (await qty.inputValue()) === '5', 5000, 'final qty 5');
    const afterFinal = await qty.inputValue();
    await sleep(300);
    voice.send(sock, interim); // the delayed interim match of the same words
    await sleep(800);
    const afterLateInterim = await qty.inputValue();
    await page.getByRole('button', { name: 'Stop Listening' }).click();
    await sleep(1200);
    const afterStop = await qty.inputValue();
    await shot(page, 'as-13-late-interim');

    const correct = afterStop === '5';
    verdict(ID, correct,
      correct
        ? `Maggi stayed at 5 after a late interim match (interim ${afterInterim} -> final ${afterFinal} -> ${afterLateInterim} -> stop ${afterStop}).`
        : `Maggi went interim ${afterInterim} -> final ${afterFinal} -> late interim ${afterLateInterim} -> after Stop ${afterStop}; expected 5. The late interim of the same utterance added a unit to the finalized line.`,
      { serverFinalParse: final, afterInterim, afterFinal, afterLateInterim, afterStop, expected: '5' });
  } finally {
    await browser.close();
  }
});
