// C52 (22 Nov 2026): a supplier's bill that says "10 BOX" but never the pieces in a box is asked once,
// on the line ("BOX of ?", a tap opens one small field), and remembered for later bills (owner). The
// read is the server's answer, stood in for with page.route as C40, C47 and C50 do. Asserted:
//   1. RADHEY OIL 1L, 10 BOX at 1,800 (its product in pieces, no box yet): Pieces "?", "BOX of ?",
//      Save off. A product counted in boxes (Kit Kat, unit BOX) isn't asked. Radhey Oil 5L, whose
//      product already says 1 BOX = 4: 2 BOX is 8 pieces at 650, "BOX of 4 · saved". A new product's
//      3 CTN asks "CTN of ?".
//   2. Tapping "BOX of ?" opens only the field; typing 12 makes the line 120 pieces at 150 and the tag
//      "BOX of 12". The new product's 12 makes 36 pieces at 100.
//   3. Save sends each line in pieces with its box; the products remember them (BOX of 12, CTN of 12,
//      counted in pieces); Kit Kat's 5 boxes stay boxes.
//   4. The next Radhey bill's 5 BOX: 60 pieces, "BOX of 12 · saved", nothing asked.
import path from 'node:path';
import { createFirm, createProduct, DIR, launch, newContext, run, shot, signIn, sleep, sql, typeMissingSalePrices, verdict, WEB } from './lib.mjs';

const ID = 'C52';
const PDF = path.join(DIR, '../../server/src/test/resources/imports/universal/loose-ssd-1195.pdf');

await run(ID, async () => {
  const f = await createFirm('c52');
  const oil1 = await createProduct(f.owner, 'Radhey Oil 1L', 150, 0, { unit: 'PC', mrp: 165 });
  const kitKat = await createProduct(f.owner, 'Kit Kat Box', 90, 10, { unit: 'BOX', mrp: 100 });
  const oil5 = await createProduct(f.owner, 'Radhey Oil 5L', 700, 0, { unit: 'PC', mrp: 800, packUnit: 'BOX', packSize: 4 });
  await f.owner.post('/suppliers', { name: 'Radhey Traders C52' });

  const preview = (rows) => JSON.stringify({
    uploadId: 'c52-stub', alreadyImported: null,
    preview: {
      target: 'PURCHASE_LINES', suggestedTarget: 'PURCHASE_LINES', fileName: 'radhey.pdf', format: 'PDF', kind: 'TABLE', docKind: 'INVOICE',
      pages: 1, pagesRead: 1, fields: [], mapping: { columns: [], missing: [] }, headingsSeen: [], titles: [],
      header: { party: 'Radhey Traders C52', invoiceNumber: 'RT/77', date: null, total: null },
      rows: rows.map((r, i) => ({ row: i, page: 1, status: 'OK', raw: [], notes: [], ...r })),
      counts: { ok: rows.length, check: 0, unread: 0 }, canImport: true, notes: [],
    },
  });
  const first = preview([
    { match: { id: oil1.id, name: 'Radhey Oil 1L', score: 1 }, values: { name: 'RADHEY OIL 1L', qty: 10, unit: 'BOX', rate: 1800, amount: 18000, cost_price: 1800, mrp: 165 } },
    { match: { id: kitKat.id, name: 'Kit Kat Box', score: 1 }, values: { name: 'KIT KAT BOX', qty: 5, unit: 'BOX', rate: 80, amount: 400, cost_price: 80, mrp: 100 } },
    { match: { id: oil5.id, name: 'Radhey Oil 5L', score: 1 }, values: { name: 'RADHEY OIL 5L', qty: 2, unit: 'BOX', rate: 2600, amount: 5200, cost_price: 2600, mrp: 800 } },
    { match: null, values: { name: 'SUNDROP OIL 1L C52', short_name: 'Sundrop Oil C52', qty: 3, unit: 'CTN', rate: 1200, amount: 3600, cost_price: 1200, mrp: 120 } },
  ]);
  const second = preview([
    { match: { id: oil1.id, name: 'Radhey Oil 1L', score: 1 }, values: { name: 'RADHEY OIL 1L', qty: 5, unit: 'BOX', rate: 1800, amount: 9000, cost_price: 1800, mrp: 165 } },
  ]);

  const browser = await launch();
  const problems = [];
  const seen = {};
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    let answer = first;
    await page.route(/\/api\/v1\/imports\/read(\?|$)/, (route) => route.fulfill({ status: 200, contentType: 'application/json', body: answer }));

    const openReview = async () => {
      await page.goto(`${WEB}/inventory`);
      const upd = page.getByRole('button', { name: /Update Inventory/i }).first();
      await upd.waitFor({ timeout: 15000 });
      await upd.click();
      await sleep(700);
      const input = page.locator('input[type="file"]').filter({ hasNot: page.locator('[accept="image/*"]') });
      for (let i = 0; i < await input.count(); i++) {
        if (/pdf/i.test((await input.nth(i).getAttribute('accept')) || '')) { await input.nth(i).setInputFiles(PDF); break; }
      }
      await page.getByText('Update Inventory from Bill').first().waitFor({ timeout: 30000 });
      await sleep(1200); // the products' details load, and a box they know is filled in
    };
    const pieces = async (i) => (await page.getByTestId(`inventory-line-pieces-unknown-${i}`).count()) ? '?' : page.getByLabel(`Pieces, row ${i + 1}`).inputValue();
    const tag = async (i) => ((await page.getByTestId(`inventory-line-box-size-${i}`).count()) ? (await page.getByTestId(`inventory-line-box-size-${i}`).innerText()).trim() : null);
    const cost = (i) => page.getByTestId(`inventory-line-cost-${i}`).inputValue();
    const save = page.getByRole('button', { name: 'Save purchase' });

    // 1.
    await openReview();
    seen.before = [];
    for (let i = 0; i < 4; i++) seen.before.push({ pieces: await pieces(i), tag: await tag(i), cost: await cost(i) });
    const want = [
      { pieces: '?', tag: 'BOX of ?' }, { pieces: '5', tag: null }, { pieces: '8', tag: 'BOX of 4 · saved', cost: '650' }, { pieces: '?', tag: 'CTN of ?' },
    ];
    want.forEach((w, i) => {
      const got = seen.before[i];
      if (got.pieces !== w.pieces || got.tag !== w.tag || (w.cost && got.cost !== w.cost)) problems.push(`line ${i + 1} first showed ${JSON.stringify(got)}, not ${JSON.stringify(w)}`);
    });
    seen.saveOff = !(await save.isEnabled());
    if (!seen.saveOff) problems.push('Save is on while a box size is asked');
    await shot(page, 'c52-asked');

    // 2.
    await page.getByTestId('inventory-line-box-size-0').click();
    const field = page.getByTestId('inventory-line-box-size-input-0');
    await field.waitFor({ timeout: 5000 });
    seen.popover = await field.locator('xpath=..').evaluate((el) => [...el.querySelectorAll('button,input,select')].length);
    if (seen.popover !== 1) problems.push(`the small card has ${seen.popover} controls, not just the field`);
    await shot(page, 'c52-field-open');
    await field.fill('12');
    await field.press('Enter');
    await sleep(300);
    seen.after0 = { pieces: await pieces(0), tag: await tag(0), cost: await cost(0) };
    if (seen.after0.pieces !== '120' || seen.after0.tag !== 'BOX of 12' || seen.after0.cost !== '150') problems.push(`after 12: ${JSON.stringify(seen.after0)}`);
    await page.getByTestId('inventory-line-box-size-3').click();
    await page.getByTestId('inventory-line-box-size-input-3').fill('12');
    await page.getByTestId('inventory-line-box-size-input-3').press('Enter');
    await sleep(300);
    seen.after3 = { pieces: await pieces(3), tag: await tag(3), cost: await cost(3) };
    if (seen.after3.pieces !== '36' || seen.after3.tag !== 'CTN of 12' || seen.after3.cost !== '100') problems.push(`the new product after 12: ${JSON.stringify(seen.after3)}`);

    // 3.
    await typeMissingSalePrices(page, 110);
    await sleep(300);
    if (!(await save.isEnabled())) {
      seen.footer = (await page.locator('body').innerText()).split('\n').filter((l) => /Pick|Type|Check|need|tap/i.test(l)).slice(0, 3);
      problems.push(`Save stays off after the answers (${seen.footer.join(' | ')})`);
    } else {
      const [res] = await Promise.all([
        page.waitForResponse((x) => new URL(x.url()).pathname === '/api/v1/purchases' && x.request().method() === 'POST', { timeout: 15000 }),
        save.click(),
      ]);
      seen.saveStatus = res.status();
      seen.sent = res.request().postDataJSON()?.items?.map((it) => ({ q: it.quantity, cu: it.caseUnit ?? null, cs: it.caseSize ?? null, cost: it.costPrice, unit: it.newProduct?.unit ?? null }));
      const wantSent = [
        { q: 120, cu: 'BOX', cs: 12, cost: 150, unit: null }, { q: 5, cu: null, cs: null, cost: 80, unit: null },
        { q: 8, cu: 'BOX', cs: 4, cost: 650, unit: null }, { q: 36, cu: 'CTN', cs: 12, cost: 100, unit: 'PC' },
      ];
      if (seen.saveStatus >= 300) problems.push(`Save purchase answered ${seen.saveStatus}`);
      if (JSON.stringify(seen.sent) !== JSON.stringify(wantSent)) problems.push(`the lines sent: ${JSON.stringify(seen.sent)}`);
      const row = (where) => sql(`select stock_quantity::numeric(12,0) || ' ' || unit || ' ' || coalesce(pack_unit,'-') || ' ' || coalesce(pack_size::numeric(12,0)::text,'-') from products where ${where}`);
      seen.products = {
        oil1: row(`id=${oil1.id}`), kitKat: row(`id=${kitKat.id}`), oil5: row(`id=${oil5.id}`),
        sundrop: row(`shop_id=${f.shopId} and name ilike 'Sundrop Oil C52%'`),
      };
      const wantProducts = { oil1: '120 PC BOX 12', kitKat: '15 BOX - -', oil5: '8 PC BOX 4', sundrop: '36 PC CTN 12' };
      for (const [k, v] of Object.entries(wantProducts)) if (seen.products[k] !== v) problems.push(`${k} is "${seen.products[k]}", not "${v}"`);
    }
    await sleep(800);

    // 4.
    answer = second;
    await openReview();
    seen.next = { pieces: await pieces(0), tag: await tag(0), cost: await cost(0) };
    if (seen.next.pieces !== '60' || seen.next.tag !== 'BOX of 12 · saved' || seen.next.cost !== '150') problems.push(`the next bill: ${JSON.stringify(seen.next)}`);
    await shot(page, 'c52-next-bill');
  } finally {
    await browser.close();
  }

  verdict(ID, problems.length === 0, problems.length === 0
    ? '10 BOX of Radhey Oil 1L asked "BOX of ?" (Pieces "?", Save off); Kit Kat counted in boxes wasn\'t asked; Radhey Oil 5L took its saved "BOX of 4" (8 pieces at 650); a new product\'s 3 CTN asked "CTN of ?". The tag opened only the field; 12 made 120 pieces at 150 and 36 at 100. Saved in pieces with their boxes, the products remembered BOX of 12 and CTN of 12, and the next Radhey bill\'s 5 BOX came in as 60 pieces, "BOX of 12 · saved", nothing asked.'
    : problems.join('; '), seen);
});
