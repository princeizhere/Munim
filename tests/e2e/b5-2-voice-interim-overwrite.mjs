// B5-2: the interim voice pre-add, followed by the final result, REPLACES an existing cart
// line's quantity instead of adding to it (Parle-G x3 + "do aur Parle-G" -> 2, not 5).
//
// Correct behaviour asserted: after the final result the Parle-G line holds 3 + 2 = 5.
import {
  WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, mockVoice, voiceItem, until, sleep,
} from './lib.mjs';

const ID = 'B5-2';

await run(ID, async () => {
  const f = await createFirm('b52');
  const parle = await createProduct(f.owner, 'Parle-G 100g', 10, 200);
  await createProduct(f.owner, 'Good Day 75g', 20, 200);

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
    // Parle-G x3 already in the cart (three taps on its card).
    for (let i = 0; i < 3; i++) await card.click();
    const qtyInput = page.getByLabel('Quantity for Parle-G 100g');
    await until(async () => (await qtyInput.inputValue()) === '3', 5000, 'qty 3');
    const before = await qtyInput.inputValue();

    await page.getByRole('button', { name: 'Voice billing' }).click();
    await until(() => voice.sockets.length >= 1, 10000, 'voice socket');
    await page.getByRole('button', { name: 'Stop Listening' }).waitFor();
    const sock = voice.sockets[0];

    // "do aur Parle-G": the live (interim) match, then the final parsed result with quantity 2.
    const item = voiceItem(parle, { quantity: 2, spoken: 'do aur parle g' });
    voice.send(sock, { type: 'interim_result', text: 'do aur parle g', products: [{ ...item }] });
    await sleep(500);
    const afterInterim = await qtyInput.inputValue();
    voice.send(sock, { type: 'result', text: 'do aur parle g', products: [item] });
    await sleep(800);
    const afterFinal = await qtyInput.inputValue();
    await shot(page, 'b5-2-voice-interim-overwrite');

    const correct = afterFinal === '5';
    verdict(ID, correct,
      correct
        ? `Parle-G line went 3 -> ${afterInterim} (interim) -> ${afterFinal} (final): the spoken 2 was added.`
        : `Parle-G line went 3 -> ${afterInterim} (interim) -> ${afterFinal} (final) for "do aur Parle-G" (qty 2); expected 5.`,
      { before, afterInterim, afterFinal, expected: '5', voiceSockets: voice.sockets.length });
  } finally {
    await browser.close();
  }
});
