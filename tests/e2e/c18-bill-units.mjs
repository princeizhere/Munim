// C18: bills keep each line's unit (29 Oct 2026).
//
// "Whatever the unit of the product is, the bill is made in that unit, whether it is piece, box,
// bag or anything": no conversion between units, and each line keeps the unit it was billed in.
// Seed: Atta in bags (Rs 300), Haldi in kg (Rs 40), Maggi in boxes (Rs 120). Correct behaviour
// asserted:
// - (a) on the Billing screen, 2 Atta, 2.5 Haldi and 1 Maggi show "bag", "kg" and "box" on each
//   line's price ("Rs. 300.00 / bag", under the name; since 30 Oct 2026 not again by the quantity),
//   and the saved bill keeps the units (2 bag, 2.5 kg, 1 box, Rs 820);
// - (b) the bill's panel on the Bills page reads "2 bag ×", "2.5 kg ×", "1 box ×";
// - (c) its share text reads "× 2 bag @", "× 2.5 kg @", "× 1 box @";
// - (d) its WhatsApp link, opened signed out (/b/<token>), shows 2 bag, 2.5 kg and 1 box, and its
//   PDF's text has them too (read with pdftotext);
// - (e) Atta's unit changed to kg afterwards leaves the bill at "2 bag";
// - (f) at phone width (390 px) the cart, the panel and the public page show the units with
//   nothing outside the screen. Since 2 Nov 2026 a phone's cart is a sheet over the products that the
//   bill bar opens: each product is tapped with the sheet closed, then the sheet opened for its quantity.
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  API, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, until, verdict, WEB,
  openPayment,
} from './lib.mjs';

const ID = 'C18';

const flat = (s) => s.replace(/\s+/g, ' ').trim();

/** pdftotext (poppler), if this machine has it. */
function pdfToText(bytes) {
  const candidates = ['/opt/homebrew/bin/pdftotext', '/usr/local/bin/pdftotext', path.join(os.homedir(), 'homebrew/bin/pdftotext')];
  const bin = candidates.find((p) => fs.existsSync(p));
  if (!bin) return null;
  const file = path.join(os.tmpdir(), `c18-${process.pid}.pdf`);
  fs.writeFileSync(file, bytes);
  try {
    return execFileSync(bin, ['-layout', file, '-'], { encoding: 'utf8' });
  } finally {
    fs.rmSync(file, { force: true });
  }
}

/**
 * Puts these products in the Billing cart at these quantities; returns each line's unit label. On a
 * phone the cart is a sheet the bill bar opens (2 Nov 2026): it's closed to tap the next product, then
 * opened again for its quantity (and left open).
 */
async function fillCart(page, lines) {
  await page.goto(`${WEB}/billing`);
  const units = {};
  const phone = page.viewportSize().width < 640; // Tailwind's sm: below it, the bill is a sheet
  const sheet = page.getByRole('dialog', { name: 'Active bill' });
  for (const [product, qty] of lines) {
    if (phone && await sheet.isVisible()) {
      await sheet.getByRole('button', { name: 'Close bill' }).click();
      await sheet.waitFor({ state: 'hidden', timeout: 5000 });
    }
    await page.getByText(product.name, { exact: true }).first().click();
    if (phone) {
      await page.getByTestId('bill-bar').click();
      await sheet.waitFor({ timeout: 10000 });
      await sleep(400); // it slides up
    }
    const box = page.getByLabel(`Quantity for ${product.name}`);
    await box.waitFor({ timeout: 15000 });
    await box.fill(qty);
    await box.blur();
    await sleep(200);
    // The unit shows on the price line under the name ("Rs. 300.00 / bag"), not again by the quantity (since 30 Oct 2026).
    const row = await box.locator('xpath=ancestor::div[contains(@class,"items-start")][1]').innerText();
    units[product.name] = { qty: await box.inputValue(), unit: /Rs\. [\d,.]+ \/ (\S+)/.exec(row)?.[1] ?? null };
  }
  return units;
}

/** Whether anything in `root` (and the page) sticks out of the screen sideways, or a unit label is cut short. */
const fitCheck = (root) => {
  const W = window.innerWidth;
  const name = (el) => `${el.tagName.toLowerCase()} "${(el.innerText || '').trim().slice(0, 30)}"`;
  const all = [root, ...root.querySelectorAll('*')].filter((el) => el.getClientRects().length > 0);
  return {
    width: W,
    scrollWidth: document.documentElement.scrollWidth,
    outside: all.filter((el) => {
      const b = el.getBoundingClientRect();
      return b.width > 0 && (b.left < -0.5 || b.right > W + 0.5);
    }).map(name).slice(0, 10),
    cut: all.filter((el) => el.tagName === 'SPAN' && el.scrollWidth > el.clientWidth + 1).map(name).slice(0, 10),
  };
};

/** fitCheck on each cart row (the row holding the line's quantity box). */
const cartRowsFit = async (page, products) => {
  const out = { width: 0, scrollWidth: 0, outside: [], cut: [] };
  for (const p of products) {
    // The quantity box's stepper, the row's right side, then the row.
    const r = await page.getByLabel(`Quantity for ${p.name}`).locator('xpath=../../..').evaluate(fitCheck);
    out.width = r.width;
    out.scrollWidth = r.scrollWidth;
    out.outside.push(...r.outside);
    out.cut.push(...r.cut);
  }
  return out;
};

await run(ID, async () => {
  const f = await createFirm('c18');
  const r = rand();
  const atta = await createProduct(f.owner, `Atta ${r}`, 300, 50, { unit: 'bag' });
  const haldi = await createProduct(f.owner, `Haldi ${r}`, 40, 50, { unit: 'kg' });
  const maggi = await createProduct(f.owner, `Maggi ${r}`, 120, 50, { unit: 'box' });
  const lines = [[atta, '2'], [haldi, '2.5'], [maggi, '1']];

  const browser = await launch();
  try {
    // ── (a) The cart, then the saved bill.
    const desk = await newContext(browser);
    await desk.addInitScript(() => {
      window.__opened = [];
      window.open = () => {
        const fake = { closed: false, close() { this.closed = true; }, location: {} };
        Object.defineProperty(fake.location, 'href', { set(v) { window.__opened.push(v); }, get() { return ''; } });
        return fake;
      };
    });
    const page = await desk.newPage();
    await signIn(page, f.email, f.password);
    const cart = await fillCart(page, lines);
    const cartOk = cart[atta.name]?.qty === '2' && cart[atta.name]?.unit === 'bag'
      && cart[haldi.name]?.qty === '2.5' && cart[haldi.name]?.unit === 'kg'
      && cart[maggi.name]?.qty === '1' && cart[maggi.name]?.unit === 'box';
    await shot(page, 'c18-a-cart');

    // A walk-in bill, paid in cash.
    await openPayment(page);
    const [resp] = await Promise.all([
      page.waitForResponse((res) => new URL(res.url()).pathname === '/api/v1/bills' && res.request().method() === 'POST',
        { timeout: 15000 }),
      page.getByRole('button', { name: 'Save Bill' }).click(),
    ]);
    const saved = await resp.json();
    const bill = await f.owner.get(`/bills/${saved.id}`);
    const unitOf = (p) => bill.items?.find((i) => i.productId === p.id);
    const billOk = resp.status() === 201
      && unitOf(atta)?.unit === 'bag' && Number(unitOf(atta)?.quantity) === 2
      && unitOf(haldi)?.unit === 'kg' && Number(unitOf(haldi)?.quantity) === 2.5
      && unitOf(maggi)?.unit === 'box' && Number(unitOf(maggi)?.quantity) === 1
      && Number(bill.totalAmount) === 820;

    // ── (b) The bill's panel.
    await page.goto(`${WEB}/bills?bill=${saved.id}`);
    const panel = page.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
    await panel.getByText(atta.name).first().waitFor({ timeout: 15000 });
    await sleep(500);
    const panelText = flat(await panel.innerText());
    const panelOk = panelText.includes('2 bag ×') && panelText.includes('2.5 kg ×') && panelText.includes('1 box ×');
    await shot(page, 'c18-b-panel');

    // ── (c) The share text.
    const share = (await f.owner.get(`/bills/${saved.id}/share-text`)).text;
    const shareOk = share.includes(`${atta.name} × 2 bag @`) && share.includes(`${haldi.name} × 2.5 kg @`)
      && share.includes(`${maggi.name} × 1 box @`);

    // ── (d) The WhatsApp link, opened signed out, and the PDF.
    await panel.getByRole('button', { name: 'WhatsApp' }).click();
    const opened = await until(async () => (await page.evaluate(() => window.__opened))[0] ?? null, 10000, 'the WhatsApp link');
    const message = decodeURIComponent(opened.split('text=')[1] ?? '');
    const link = (message.match(/View or download: (\S+)/) ?? [])[1] ?? null;
    let linkText = '', linkOk = false;
    if (link) {
      const cust = await newContext(browser);
      const cp = await cust.newPage();
      await cp.goto(link);
      await cp.getByText(bill.billNumber).first().waitFor({ timeout: 15000 });
      linkText = flat(await cp.locator('body').innerText());
      linkOk = linkText.includes('2 bag ×') && linkText.includes('2.5 kg ×') && linkText.includes('1 box ×');
      await shot(cp, 'c18-d-link');
      await cust.close();
    }
    const pdf = await fetch(`${API}/api/v1/bills/${saved.id}/pdf`, { headers: { Cookie: f.owner.cookie, 'X-Shop-Id': String(f.shopId) } });
    const pdfBytes = Buffer.from(await pdf.arrayBuffer());
    const pdfText = pdfToText(pdfBytes);
    const pdfOk = pdf.status === 200 && pdfBytes.subarray(0, 5).toString() === '%PDF-'
      && (pdfText == null || (/\b2 bag\b/.test(pdfText) && /\b2\.5 kg\b/.test(pdfText) && /\b1 box\b/.test(pdfText)));

    // ── (e) Atta's unit changed later: the bill keeps 2 bag.
    await f.owner.put(`/products/${atta.id}`, { name: atta.name, sellingPrice: 300, unit: 'kg' });
    const after = await f.owner.get(`/bills/${saved.id}`);
    const shareAfter = (await f.owner.get(`/bills/${saved.id}/share-text`)).text;
    const keptOk = after.items.find((i) => i.productId === atta.id)?.unit === 'bag' && shareAfter.includes(`${atta.name} × 2 bag @`);
    await f.owner.put(`/products/${atta.id}`, { name: atta.name, sellingPrice: 300, unit: 'bag' });

    // ── (f) Phone width.
    const phone = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const pp = await phone.newPage();
    await signIn(pp, f.email, f.password);
    const phoneCart = await fillCart(pp, lines);
    const phoneCartOk = phoneCart[atta.name]?.unit === 'bag' && phoneCart[haldi.name]?.unit === 'kg' && phoneCart[maggi.name]?.unit === 'box';
    await pp.getByLabel(`Quantity for ${maggi.name}`).scrollIntoViewIfNeeded();
    const cartFit = await cartRowsFit(pp, [atta, haldi, maggi]);
    await shot(pp, 'c18-f-phone-cart');
    await pp.goto(`${WEB}/bills?bill=${saved.id}`);
    const phonePanel = pp.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
    await phonePanel.getByText(atta.name).first().waitFor({ timeout: 15000 });
    await sleep(600);
    const phonePanelText = flat(await phonePanel.innerText());
    const panelFit = await phonePanel.evaluate(fitCheck);
    await shot(pp, 'c18-f-phone-panel');
    let linkFit = null;
    if (link) {
      const cust = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
      const cp = await cust.newPage();
      await cp.goto(link);
      await cp.getByText(bill.billNumber).first().waitFor({ timeout: 15000 });
      linkFit = await cp.locator('#root').evaluate(fitCheck);
      await shot(cp, 'c18-f-phone-link');
      await cust.close();
    }
    const fits = (x) => !!x && x.scrollWidth <= x.width && x.outside.length === 0 && x.cut.length === 0;
    const phoneOk = phoneCartOk && fits(cartFit) && fits(panelFit) && fits(linkFit)
      && phonePanelText.includes('2 bag ×') && phonePanelText.includes('2.5 kg ×') && phonePanelText.includes('1 box ×');

    const details = {
      cart, cartOk, bill: bill.items?.map((i) => `${i.productName}: ${i.quantity} ${i.unit} @ ${i.unitPrice}`), total: bill.totalAmount, billOk,
      panelText: panelText.slice(0, 400), panelOk, share, shareOk, link, linkText: linkText.slice(0, 400), linkOk,
      pdf: { status: pdf.status, text: pdfText == null ? 'pdftotext not installed: only the file checked' : flat(pdfText).slice(0, 400) }, pdfOk,
      after: after.items?.map((i) => `${i.productName}: ${i.unit}`), keptOk,
      phoneCart, cartFit, panelFit, linkFit, phoneOk,
    };
    const correct = cartOk && billOk && panelOk && shareOk && linkOk && pdfOk && keptOk && phoneOk;
    verdict(ID, correct,
      correct
        ? `Billed 2 bag Atta, 2.5 kg Haldi and 1 box Maggi (Rs 820) from the Billing screen: the cart showed bag, kg and box on each line's price, and the saved bill kept them; the bill panel, the share text, the signed-out /b/ link page and the PDF${pdfText == null ? ' (file only: no pdftotext)' : '\'s text'} all read 2 bag, 2.5 kg and 1 box; changing Atta's unit to kg later left the bill at 2 bag; at 390 px the cart, the panel and the link page showed the units with nothing outside the screen.`
        : 'Line units did not show or keep as expected (see details).',
      details);
  } finally {
    await browser.close();
  }
});
