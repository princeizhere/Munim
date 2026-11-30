// C21: the per-bill price edit by double-tap on phones (30 Oct 2026).
//
// C5 and C11 change a bill line's price with a mouse double-click. This one uses real touch input
// on the two phone engines Playwright has: WebKit (Safari's engine) as an iPhone 15 and Chromium
// as a Pixel 7, each with the device's screen, touch and mobile viewport.
//
// Correct behaviour asserted, on each engine:
// (a) Two taps on the Owner's line price (page.touchscreen.tap, 120 ms apart) open the price box:
//     it's focused, its keyboard is the number pad (inputmode "decimal"), and the old price is
//     selected, so typing 400 replaces it; Enter keeps Rs 400. The page doesn't zoom (scale 1, and
//     the price has touch-action: manipulation, which is what stops a phone's double-tap zoom)
//     and no text gets selected (user-select: none).
// (b) Two locator.tap() calls open it too; 999 then Esc puts Rs 400 back.
// (c) With the browser's own dblclick blocked (as on an iPhone that sends no dblclick for two
//     taps), two taps still open it; 410 then a tap elsewhere on the line keeps Rs 410.
// (d) A single tap on the price, and two taps 700 ms apart, open nothing; + and − on the line still
//     change the quantity (2, then 1), and a tap on the quantity box focuses it.
// (e) A Cashier's two taps (both ways) open nothing, and their price has no double-click hint.
// The events each engine fired for the first double-tap are recorded (whether a dblclick came).
// Since 2 Nov 2026 a phone's bill is a sheet over the products: the product is tapped, then the bill
// bar, and everything above happens on the line in that sheet. The sheet closes on Esc, but the Esc that
// cancels the price box in (b) only undoes the price: the sheet stays open (b.sheetOpenAfterEsc; fixed
// 3 Nov 2026, it used to close the sheet too).
import crypto from 'node:crypto';
import fs from 'node:fs';
import { chromium, webkit, devices } from 'playwright';
import {
  Api, createFirm, createProduct, newContext, shot, signIn, verdict, run, rand, sleep, WEB,
} from './lib.mjs';

const ID = 'C21';
const HINT = 'Double-click to change the price for this bill';
const ENGINES = [
  { tag: 'webkit-iphone15', type: webkit, device: 'iPhone 15' },
  { tag: 'chromium-pixel7', type: chromium, device: 'Pixel 7' },
];

/** Logs every pointer, touch, mouse and click event (window, capture), and can block dblclick. */
function eventLog() {
  window.__ev = [];
  window.__blockDblclick = false;
  for (const t of ['pointerdown', 'pointerup', 'pointercancel', 'touchstart', 'touchend', 'mousedown', 'mouseup', 'click', 'dblclick']) {
    window.addEventListener(t, (e) => {
      window.__ev.push({ t, at: Math.round(e.timeStamp), type: e.pointerType || undefined, detail: e.detail, on: e.target?.tagName });
    }, { capture: true, passive: true });
  }
  window.addEventListener('dblclick', (e) => { if (window.__blockDblclick) e.stopImmediatePropagation(); }, { capture: true });
}

const events = (page) => page.evaluate(() => window.__ev.splice(0));
const opened = (box, ms = 1500) => box.waitFor({ state: 'visible', timeout: ms }).then(() => true, () => false);
/** The page's zoom, and any page text selected (the price box selecting its own old price doesn't count). */
const view = (page) => page.evaluate(() => {
  const a = document.activeElement;
  const inField = !!a && (a.tagName === 'INPUT' || a.tagName === 'TEXTAREA');
  return { scale: window.visualViewport ? window.visualViewport.scale : 1, selected: inField ? '' : String(window.getSelection()) };
});

async function center(loc) {
  await loc.scrollIntoViewIfNeeded();
  const b = await loc.boundingBox();
  return { x: b.x + b.width / 2, y: b.y + b.height / 2 };
}

/** Two taps on the same spot, `gap` ms apart. */
async function doubleTap(page, loc, gap = 120) {
  const { x, y } = await center(loc);
  await page.touchscreen.tap(x, y);
  await sleep(gap);
  await page.touchscreen.tap(x, y);
}

/** The cart line of `name` (the row holding its quantity box). */
const cartRow = (page, name) => page.getByLabel(`Quantity for ${name}`).locator('xpath=../../..');

async function addToCart(page, name) {
  // Signing in leaves /login for the start page first (/billing for the Owner): wait until the
  // app is there, or going to /billing races that last step and is cut off by it.
  await page.waitForURL((u) => u.pathname !== '/' && !u.pathname.startsWith('/login'), { timeout: 20000 });
  await page.locator('aside.sidebar').waitFor({ state: 'attached', timeout: 20000 });
  // The sign-in page and its route both move to the start page (a second replace of the same
  // address, a moment later): a goto racing that one is cut off by it, so it's tried again.
  for (let tries = 0; ; tries++) {
    try {
      await page.goto(`${WEB}/billing`);
      break;
    } catch (err) {
      if (tries >= 2 || !/interrupted by another navigation/.test(err.message)) throw err;
      await sleep(300);
    }
  }
  await page.getByText(name, { exact: true }).first().tap();
  await openSheet(page);
  await page.getByLabel(`Quantity for ${name}`).waitFor({ timeout: 15000 });
}

/** The bill bar opens the bill as a sheet (phones, since 2 Nov 2026); it slides up. */
async function openSheet(page) {
  await page.getByTestId('bill-bar').tap();
  await page.getByRole('dialog', { name: 'Active bill' }).waitFor({ timeout: 15000 });
  await sleep(400);
}

async function ownerRun(browser, eng, f, name) {
  const ctx = await newContext(browser, devices[eng.device]);
  await ctx.addInitScript(eventLog);
  const page = await ctx.newPage();
  try {
    await signIn(page, f.email, f.password);
    await addToCart(page, name);
    const price = page.getByTitle(HINT);
    await price.waitFor({ timeout: 15000 });
    const box = page.getByLabel(`Price for ${name}`);
    const meta = await page.evaluate(() => document.querySelector('meta[name="viewport"]')?.content ?? null);
    const style = await price.evaluate((el) => {
      const cs = getComputedStyle(el);
      const ta = cs.touchAction ?? cs.getPropertyValue('touch-action');
      return {
        touchAction: ta || null,
        // macOS WebKit has no touch-action (iOS WebKit does): then the class that sets it is checked.
        touchActionSupported: CSS.supports('touch-action', 'manipulation'),
        hasManipulationClass: el.classList.contains('touch-manipulation'),
        userSelect: cs.userSelect || cs.webkitUserSelect,
      };
    });
    const zoomGuard = style.touchAction === 'manipulation' || (!style.touchActionSupported && style.hasManipulationClass);
    await events(page);

    // (a) page.touchscreen.tap twice, 120 ms apart.
    await doubleTap(page, price);
    const aOpened = await opened(box);
    const aEvents = await events(page);
    const aView = await view(page);
    const aEditor = aOpened ? await box.evaluate((el) => ({
      focused: document.activeElement === el, inputMode: el.inputMode || el.getAttribute('inputmode'), type: el.type,
      value: el.value, allSelected: el.selectionStart === 0 && el.selectionEnd === el.value.length,
    })) : null;
    await shot(page, `c21-${eng.tag}-a-editor`);
    let aTyped = null;
    let aAfter = null;
    if (aOpened) {
      await page.keyboard.type('400');
      aTyped = await box.inputValue();
      await page.keyboard.press('Enter');
      await sleep(300);
      aAfter = (await price.innerText()).trim();
    }
    const aOk = aOpened && !!aEditor?.focused && aEditor.inputMode === 'decimal' && aEditor.allSelected
      && aTyped === '400' && aAfter === 'Rs. 400.00 / PC' && aView.scale === 1 && aView.selected === '' && zoomGuard
      && style.userSelect === 'none';

    // (b) locator.tap() twice.
    await price.scrollIntoViewIfNeeded();
    await events(page);
    await price.tap();
    await price.tap();
    const bOpened = await opened(box);
    const bEvents = await events(page);
    const bDowns = bEvents.filter((e) => e.t === 'pointerdown');
    const bGapMs = bDowns.length >= 2 ? bDowns[1].at - bDowns[0].at : null;
    let bAfter = null;
    if (bOpened) {
      await page.keyboard.type('999');
      await page.keyboard.press('Escape');
      await sleep(300);
      bAfter = (await price.innerText()).trim();
    }
    const bOk = bOpened && bAfter === 'Rs. 400.00 / PC';
    // That Esc also reaches the sheet's own Esc (it closes the sheet): noted, and the sheet opened again.
    const bSheetOpenAfterEsc = await page.getByRole('dialog', { name: 'Active bill' }).isVisible();
    if (!bSheetOpenAfterEsc) await openSheet(page); // so (c) to (e) still run when (b) fails

    // (c) The browser's own dblclick blocked: as on an iPhone that sends none for two taps.
    await page.evaluate(() => { window.__blockDblclick = true; });
    await doubleTap(page, price);
    const cOpened = await opened(box);
    let cAfter = null;
    if (cOpened) {
      await page.keyboard.type('410');
      await cartRow(page, name).locator('span.truncate').first().tap(); // a tap elsewhere on the line
      await sleep(300);
      cAfter = (await price.innerText()).trim();
    }
    await page.evaluate(() => { window.__blockDblclick = false; });
    await shot(page, `c21-${eng.tag}-c-after`);
    const cOk = cOpened && cAfter === 'Rs. 410.00 / PC';

    // (d) Single taps.
    await price.tap();
    const oneTap = await opened(box, 700);
    await doubleTap(page, price, 700);
    const slowTaps = await opened(box, 700);
    const dView = await view(page);
    const row = cartRow(page, name);
    const qty = page.getByLabel(`Quantity for ${name}`);
    await row.locator('button').nth(1).tap(); // +
    await sleep(200);
    const qtyPlus = await qty.inputValue();
    await row.locator('button').nth(0).tap(); // −
    await sleep(200);
    const qtyMinus = await qty.inputValue();
    await qty.tap();
    await sleep(200);
    const qtyFocused = await qty.evaluate((el) => document.activeElement === el);
    const boxAfterTaps = await box.count();
    await qty.blur();
    const dOk = !oneTap && !slowTaps && dView.scale === 1 && dView.selected === ''
      && qtyPlus === '2' && qtyMinus === '1' && qtyFocused && boxAfterTaps === 0;
    await shot(page, `c21-${eng.tag}-d-single-taps`);

    const summarise = (list) => list.map((e) => `${e.t}${e.type ? `(${e.type})` : ''}${e.t === 'click' || e.t === 'dblclick' ? `[${e.detail}]` : ''}@${e.on}`).join(' ');
    return {
      ok: aOk && bOk && bSheetOpenAfterEsc && cOk && dOk,
      meta, style, zoomGuard,
      a: { opened: aOpened, nativeDblclick: aEvents.some((e) => e.t === 'dblclick'), events: summarise(aEvents), view: aView, editor: aEditor, typed: aTyped, after: aAfter, ok: aOk },
      b: { opened: bOpened, nativeDblclick: bEvents.some((e) => e.t === 'dblclick'), tapGapMs: bGapMs, after: bAfter, sheetOpenAfterEsc: bSheetOpenAfterEsc, ok: bOk },
      c: { opened: cOpened, after: cAfter, ok: cOk },
      d: { oneTap, slowTaps, view: dView, qtyPlus, qtyMinus, qtyFocused, boxAfterTaps, ok: dOk },
    };
  } finally {
    await ctx.close();
  }
}

async function cashierRun(browser, eng, cashier, name) {
  const ctx = await newContext(browser, devices[eng.device]);
  const page = await ctx.newPage();
  try {
    await signIn(page, cashier.email, cashier.password);
    await addToCart(page, name);
    const price = cartRow(page, name).getByText('Rs. 430.00 / PC');
    await doubleTap(page, price);
    await sleep(500);
    await price.tap();
    await price.tap();
    await sleep(500);
    const boxes = await page.getByLabel(`Price for ${name}`).count();
    const hints = await page.getByTitle(HINT).count();
    const still = (await price.innerText()).trim();
    await shot(page, `c21-${eng.tag}-e-cashier`);
    return { ok: boxes === 0 && hints === 0 && still === 'Rs. 430.00 / PC', boxes, hints, still };
  } finally {
    await ctx.close();
  }
}

await run(ID, async () => {
  const missing = ENGINES.filter((e) => !fs.existsSync(e.type.executablePath())).map((e) => e.type.name());
  if (missing.length) throw new Error(`Playwright's ${missing.join(' and ')} isn't installed: run \`npx playwright install ${missing.join(' ')}\` in tests/e2e`);

  const f = await createFirm('c21');
  const r = rand();
  const name = `Atta ${r}`;
  await createProduct(f.owner, name, 430, 50);
  const cashier = { email: `cashier-c21-${r}@verify.test`, password: 'Cash-' + crypto.randomBytes(5).toString('hex') };
  await f.owner.post('/people', {
    name: `Cashier ${r}`, email: cashier.email, password: cashier.password, firms: [{ shopId: f.shopId, role: 'CASHIER' }],
  });
  await new Api(f.shopId).login(cashier.email, cashier.password);

  const out = {};
  for (const eng of ENGINES) {
    const browser = await eng.type.launch({ headless: !process.env.HEADED });
    try {
      out[eng.tag] = { owner: await ownerRun(browser, eng, f, name), cashier: await cashierRun(browser, eng, cashier, name) };
    } finally {
      await browser.close();
    }
    out[eng.tag].ok = out[eng.tag].owner.ok && out[eng.tag].cashier.ok;
  }

  const correct = ENGINES.every((e) => out[e.tag].ok);
  const native = ENGINES.map((e) => `${e.device}: ${out[e.tag].owner.a.nativeDblclick ? 'the browser sent a dblclick' : 'no dblclick from the browser'}`).join('; ');
  verdict(ID, correct,
    correct
      ? `On WebKit as an iPhone 15 and Chromium as a Pixel 7, two taps on the Owner's line price opened the price box (focused, number pad, old price selected, no zoom or text selection): 400 + Enter kept Rs 400, 999 + Esc put Rs 400 back, and with the browser's dblclick blocked two taps still opened it (410 kept by a tap elsewhere). Single taps opened nothing and + / − / the quantity box still worked; a Cashier's two taps opened nothing. (${native}.)`
      : `Double-tapping a bill line's price on a phone did not behave as expected (${native}).`,
    out);
});
