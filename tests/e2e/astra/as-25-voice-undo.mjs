// AS-25: the voice "undo" (REMOVE_LAST) command never removes anything. The parser returns
// REMOVE_LAST with productId null, and BillingPage's "unmatched item" guard (line 540)
// skips it before the REMOVE_LAST branch (line 559) is reached.
//
// The voice result is the server's own answer for "undo" (POST /voice/parse-command, the
// regex path the stream also uses when the LLM fails), sent on the mocked /ws/voice.
//
// Correct behaviour asserted: with Parle-G then Maggi in the cart, "undo" leaves only Parle-G.
import { createFirm, createProduct, launch, shot, verdict, run, sleep, until } from '../lib.mjs';
import { openBilling, startVoice, parse, cartLines } from './common.mjs';

const ID = 'AS-25';

await run(ID, async () => {
  const f = await createFirm('as25');
  await createProduct(f.owner, 'Parle-G 100g', 10, 200);
  await createProduct(f.owner, 'Maggi 70g', 14, 200);
  const undo = await parse(f.owner, 'undo');

  const browser = await launch({ voice: true });
  try {
    const { page, voice } = await openBilling(browser, f, { waitFor: /Parle-G 100g/ });
    await page.getByRole('button', { name: /Parle-G 100g/ }).click();
    await page.getByRole('button', { name: /Maggi 70g/ }).click();
    await until(async () => (await cartLines(page)).length === 2, 5000, 'two lines');
    const before = await cartLines(page);

    const sock = await startVoice(page, voice);
    voice.send(sock, { type: 'result', text: 'undo', products: undo });
    await sleep(1200);
    const panelSays = (await page.getByText(/Removed last item|not found/).allInnerTexts()).join(' | ');
    const after = await cartLines(page);
    await shot(page, 'as-25-voice-undo');

    const correct = after.length === 1 && after[0].name === 'Parle-G 100g';
    verdict(ID, correct,
      correct
        ? '"undo" removed the last line (Maggi).'
        : `"undo": the voice panel says "${panelSays}" but the cart still has ${after.map((l) => `${l.name} x${l.qty}`).join(', ')}; expected only Parle-G 100g.`,
      { serverParseOfUndo: undo, cartBefore: before, voicePanelSays: panelSays, cartAfter: after, expected: [{ name: 'Parle-G 100g', qty: '1' }] });
  } finally {
    await browser.close();
  }
});
