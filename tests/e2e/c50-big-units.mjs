// C50 (22 Nov 2026): a product's big unit, where the owner sees stock and buys it.
//   1. Inventory shows Xpert Bar (1 CART = 180 PC, 920 in stock) as "5 CART + 20 PC" with "920 PC" under
//      it (owner: "so you don't have to divide in your head"); a product with no big unit shows as before.
//   2. Billing's box card says "5 CART in Stock", not a bare "5".
//   3. Update Inventory: a bill line of 2 CS + 5 EA (read as 53 pieces, 5 of them loose: the server's
//      answer, stood in for with page.route as C40 and C47 do) shows as two lines, as the company's bill
//      prints it: 48 pieces with Boxes 2 "CS of 24", then 5 pieces marked "Loose". Saving buys both lines
//      of one new product, which remembers its case (CS of 24) and has 53 in stock.
import path from 'node:path';
import { createFirm, createProduct, DIR, launch, newContext, run, shot, signIn, sleep, sql, typeMissingSalePrices, verdict, WEB } from './lib.mjs';

const ID = 'C50';
const PDF = path.join(DIR, '../../server/src/test/resources/imports/universal/loose-ssd-1195.pdf');
const NAME = 'CERELAC STG1 Wheat Apple 24x300g WS IN';

await run(ID, async () => {
  const f = await createFirm('c50');
  const xpert = await createProduct(f.owner, 'Xpert Bar', 9, 920, { unit: 'PC', mrp: 10, packUnit: 'CART', packSize: 180 });
  const plain = await createProduct(f.owner, 'Plain Atta', 40, 40, { unit: 'PC', mrp: 45 });
  await f.owner.post('/suppliers', { name: 'Shree Sai C50' });

  const read = JSON.stringify({
    uploadId: 'c50-stub', alreadyImported: null,
    preview: {
      target: 'PURCHASE_LINES', suggestedTarget: 'PURCHASE_LINES', fileName: 'loose-ssd-1195.pdf', format: 'PDF', kind: 'TABLE', docKind: 'INVOICE',
      pages: 1, pagesRead: 1, fields: [], mapping: { columns: [], missing: [] }, headingsSeen: [], titles: [],
      header: { party: 'Shree Sai C50', invoiceNumber: 'SSD/1195', date: null, total: null },
      rows: [
        { row: 0, page: 1, status: 'OK', raw: [], match: null, notes: ['2 CS + 5 loose = 53 pieces (24 in 1 CS)'],
          values: { name: NAME, short_name: 'Cerelac 1 C50', qty: 53, unit: 'PC', rate: 244.65, amount: 12966.45, cost_price: 244.65,
            mrp: 280, case_unit: 'CS', case_size: 24, loose: 5 } },
      ],
      counts: { ok: 1, check: 0, unread: 0 }, canImport: true, notes: [],
    },
  });

  const browser = await launch();
  const problems = [];
  const seen = {};
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);

    // 1. Inventory.
    await page.goto(`${WEB}/inventory`);
    // A row of the stock list: a grid of its cells (the heading row has no product name).
    const row = (name) => page.locator('div[style*="grid"]').filter({ hasText: name }).filter({ has: page.getByTestId('inventory-stock') }).first();
    await row('Xpert Bar').waitFor({ timeout: 20000 });
    seen.xpert = { stock: (await row('Xpert Bar').getByTestId('inventory-stock').innerText()).trim(),
      under: (await row('Xpert Bar').getByTestId('inventory-stock-unit').innerText()).trim() };
    seen.plain = { stock: (await row('Plain Atta').getByTestId('inventory-stock').innerText()).trim(),
      under: (await row('Plain Atta').getByTestId('inventory-stock-unit').innerText()).trim() };
    if (seen.xpert.stock !== '5 CART + 20 PC') problems.push(`Inventory shows Xpert Bar as "${seen.xpert.stock}", not "5 CART + 20 PC"`);
    if (seen.xpert.under !== '920 PC') problems.push(`under it: "${seen.xpert.under}", not "920 PC"`);
    if (seen.plain.stock !== '40' || seen.plain.under !== 'PC') problems.push(`a product with no big unit changed: ${JSON.stringify(seen.plain)}`);
    await shot(page, 'c50-inventory');

    // 2. Billing's box card.
    await page.goto(`${WEB}/billing`);
    const boxCard = page.getByTestId('product-card-box').filter({ hasText: 'Xpert Bar' }).first();
    await boxCard.waitFor({ timeout: 20000 });
    seen.boxCard = (await boxCard.innerText()).replace(/\s+/g, ' ').trim();
    if (!/5 CART in Stock/i.test(seen.boxCard)) problems.push(`billing's box card says "${seen.boxCard.slice(0, 80)}", not "5 CART in Stock"`);
    await shot(page, 'c50-billing-box-card');

    // 3. Update Inventory's review of 2 CS + 5 EA.
    await page.route(/\/api\/v1\/imports\/read(\?|$)/, (route) => route.fulfill({ status: 200, contentType: 'application/json', body: read }));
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
    await sleep(800);
    seen.rows = await page.getByLabel(/^Pieces, row \d+/).count();
    seen.pieces = [];
    for (let i = 0; i < seen.rows; i++) seen.pieces.push(await page.getByLabel(`Pieces, row ${i + 1}`).inputValue());
    const boxes0 = page.getByTestId('inventory-line-boxes-0');
    seen.boxes0 = await boxes0.evaluate((el) => (el.tagName === 'INPUT' ? el.value : el.textContent)).catch(() => null);
    seen.boxes0Label = await boxes0.locator('xpath=..').innerText().catch(() => '');
    seen.boxes1 = (await page.getByTestId('inventory-line-boxes-1').innerText().catch(() => '')).trim();
    if (seen.rows !== 2) problems.push(`the review has ${seen.rows} lines, not 2`);
    if (JSON.stringify(seen.pieces) !== JSON.stringify(['48', '5'])) problems.push(`the lines' pieces are ${seen.pieces.join(', ')}, not 48 and 5`);
    if (seen.boxes0 !== '2' || !/CS of 24/.test(seen.boxes0Label)) problems.push(`line 1's boxes: ${seen.boxes0} (${seen.boxes0Label}), not 2 "CS of 24"`);
    if (seen.boxes1 !== 'Loose') problems.push(`line 2's boxes: "${seen.boxes1}", not "Loose"`);
    await shot(page, 'c50-review-split');

    // Save: both lines of one new product.
    await typeMissingSalePrices(page, 260);
    await sleep(300);
    const save = page.getByRole('button', { name: 'Save purchase' });
    seen.saveEnabled = await save.isEnabled();
    if (!seen.saveEnabled) {
      seen.footer = (await page.locator('body').innerText()).split('\n').filter((l) => /Pick|Type|Check|need/i.test(l)).slice(0, 3);
      problems.push(`Save stays off (${seen.footer.join(' | ')})`);
    } else {
      const [res] = await Promise.all([
        page.waitForResponse((x) => new URL(x.url()).pathname === '/api/v1/purchases' && x.request().method() === 'POST', { timeout: 15000 }),
        save.click(),
      ]);
      seen.saveStatus = res.status();
      seen.sent = res.request().postDataJSON()?.items?.map((it) => ({ quantity: it.quantity, caseUnit: it.caseUnit ?? null, caseSize: it.caseSize ?? null }));
      const saved = await res.json().catch(() => ({}));
      const ids = [...new Set((saved.items ?? []).map((it) => it.productId))];
      seen.products = ids.length;
      if (seen.saveStatus >= 300) problems.push(`Save purchase answered ${seen.saveStatus}`);
      if (JSON.stringify(seen.sent) !== JSON.stringify([{ quantity: 48, caseUnit: 'CS', caseSize: 24 }, { quantity: 5, caseUnit: null, caseSize: null }])) {
        problems.push(`the purchase's lines were ${JSON.stringify(seen.sent)}`);
      }
      if (ids.length === 1) {
        seen.product = sql(`select stock_quantity || ' ' || coalesce(pack_unit,'') || ' ' || coalesce(pack_size::text,'') from products where id=${ids[0]}`);
        if (!/^53(\.0+)? CS 24(\.0+)?$/.test(seen.product)) problems.push(`the product is "${seen.product}", not 53 in stock with CS of 24`);
      } else problems.push(`the two lines made ${ids.length} products`);
    }
    void xpert; void plain;
  } finally {
    await browser.close();
  }

  verdict(ID, problems.length === 0, problems.length === 0
    ? 'Inventory showed Xpert Bar as "5 CART + 20 PC" over "920 PC" (a product with no big unit unchanged); billing\'s box card said "5 CART in Stock"; Update Inventory showed 2 CS + 5 EA as two lines, 48 pieces with Boxes 2 "CS of 24" and 5 pieces "Loose", and saving bought both of one new product with 53 in stock and its case CS of 24.'
    : problems.join('; '), seen);
});
