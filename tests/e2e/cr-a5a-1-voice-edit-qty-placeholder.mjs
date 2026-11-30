// CR-A5a-1: a quantity set by voice ("set Parle-G to 5") overwrote the unit a LATER utterance's
// live match had already pre-added to the same line ("add 2 Parle-G"), so that later final took
// back a unit that was no longer there: 2 -> set 5 -> add 2 gave 6 instead of 7.
//
// Correct behaviour asserted: the line ends at 5 + 2 = 7.
import {
  WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, mockVoice, voiceItem, until, sleep,
} from './lib.mjs';

const ID = 'CR-A5a-1';

await run(ID, async () => {
  const f = await createFirm('cra5a1');
  const parle = await createProduct(f.owner, 'Parle-G 100g', 10, 200);

  const browser = await launch({ voice: true });
  try {
    const ctx = await newContext(browser);
    await ctx.grantPermissions(['microphone'], { origin: WEB });
    const page = await ctx.newPage();
    const voice = await mockVoice(page);
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/billing');
    const card = page.getByRole('button', { name: /Parle-G 100g/ });
    await card.waitFor();
    for (let i = 0; i < 2; i++) await card.click();
    const qtyInput = page.getByLabel('Quantity for Parle-G 100g');
    await until(async () => (await qtyInput.inputValue()) === '2', 5000, 'qty 2');

    await page.getByRole('button', { name: 'Voice billing' }).click();
    await until(() => voice.sockets.length >= 1, 10000, 'voice socket');
    await page.getByRole('button', { name: 'Stop Listening' }).waitFor();
    const sock = voice.sockets[0];

    const setFive = voiceItem(parle, { quantity: 5, action: 'EDIT_QTY', spoken: 'parle g paanch karo' });
    const addTwo = voiceItem(parle, { quantity: 2, spoken: 'do aur parle g' });
    // Utterance 2's live match arrives (pre-adds a unit) before utterance 1's final.
    voice.send(sock, { type: 'interim_result', utterance: 2, text: 'do aur parle g', products: [{ ...addTwo }] });
    await sleep(500);
    const afterInterim = await qtyInput.inputValue();
    voice.send(sock, { type: 'result', utterance: 1, text: 'parle g paanch karo', products: [setFive] });
    await sleep(800);
    const afterSet = await qtyInput.inputValue();
    voice.send(sock, { type: 'result', utterance: 2, text: 'do aur parle g', products: [addTwo] });
    await sleep(800);
    const afterFinal = await qtyInput.inputValue();
    await shot(page, 'cr-a5a-1-voice-edit-qty-placeholder');

    const correct = afterFinal === '7';
    verdict(ID, correct,
      `Parle-G line went 2 -> ${afterInterim} (live "add 2") -> ${afterSet} ("set 5" final) -> ${afterFinal} ("add 2" final); expected 7.`,
      { afterInterim, afterSet, afterFinal, expected: '7' });
  } finally {
    await browser.close();
  }
});
