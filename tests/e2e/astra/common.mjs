// Helpers shared by the Astra (25 Oct 2026 review) checks in this folder.
import { WEB, signIn, mockVoice, until } from '../lib.mjs';

/** Signs in and opens /billing with a granted fake microphone and a mocked /ws/voice. */
export async function openBilling(browser, f, { waitFor } = {}) {
  const ctx = await browser.newContext({ timezoneId: 'Asia/Kolkata', locale: 'en-IN', viewport: { width: 1440, height: 900 } });
  await ctx.grantPermissions(['microphone'], { origin: WEB });
  const page = await ctx.newPage();
  const voice = await mockVoice(page);
  await signIn(page, f.email, f.password);
  await page.goto(WEB + '/billing');
  if (waitFor) await page.getByRole('button', { name: waitFor }).first().waitFor();
  return { ctx, page, voice };
}

/** Opens the voice panel and waits for its (mocked) socket. Returns that socket entry. */
export async function startVoice(page, voice) {
  const before = voice.sockets.length;
  await page.getByRole('button', { name: 'Voice billing' }).click();
  await until(() => voice.sockets.length > before, 10000, 'voice socket');
  await page.getByRole('button', { name: 'Stop Listening' }).waitFor();
  return voice.sockets[voice.sockets.length - 1];
}

/** What the server's own parser returns for this text (POST /voice/parse-command, the regex path). */
export function parse(owner, text) {
  return owner.post('/voice/parse-command', { text });
}

/** The cart's lines as {name, qty} read from the Active Bill panel. */
export async function cartLines(page) {
  return page.evaluate(() => [...document.querySelectorAll('input[aria-label^="Quantity for "]')]
    .map((i) => ({ name: i.getAttribute('aria-label').replace('Quantity for ', ''), qty: i.value })));
}

/** An interim match as CommandParserService.interimMatch sends it: name only, quantity 0, no price. */
export function interimItem(product, text) {
  return {
    action: 'ADD', productName: text, productId: product.id, matchedName: product.name, quantity: 0, price: null,
    originalText: text, matched: true, message: product.name,
  };
}
