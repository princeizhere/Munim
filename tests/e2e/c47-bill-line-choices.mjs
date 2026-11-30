// C47 (22 Nov 2026): Update Inventory's review asks about a bill line the firm's own names leave open
// (owner: "MAGGI MASALA-AE-MAGIC (Rs 5) should be MAGGI MASALA, not noodles"). The server marks such
// lines (NameMatch; its rules are in server/src/test, NameMatchTest and OwnNamesPurchaseReadTest); this
// checks what the owner sees and does. The read is stood in for (page.route, as C40 does) with what the
// server answers for such a bill. Correct behaviour asserted:
//   1. A line two products could be ("MAGGI 2MIN MASALA NOODLES 5/-": Maggi or Maggi Masala) shows
//      "Which one?" with both, and New product; a line matched by part of its name ("EVERYDAY DAIRY
//      WHITENER 400G" as Everyday) shows "Bill says …: is it this?" with It's right. Save waits for both.
//   2. "New product" settles the first (row 2 still asks, Save stays off); a fresh review asks again.
//   3. Picking "Maggi Masala" makes the line that product; It's right settles the second; Save purchase
//      then buys 10 Maggi Masala, 2 Everyday and 24 Kit Kat, and the Maggi noodles' stock is untouched.
import path from 'node:path';
import { createFirm, createProduct, DIR, launch, newContext, run, shot, signIn, sleep, sql, verdict, WEB } from './lib.mjs';

const ID = 'C47';
const PDF = path.join(DIR, '../../server/src/test/resources/imports/universal/nestle-ssd-1187.pdf');

await run(ID, async () => {
  const f = await createFirm('c47');
  const noodles = await createProduct(f.owner, 'Maggi', 4.5, 100, { unit: 'BOX', mrp: 5 });
  const masala = await createProduct(f.owner, 'Maggi Masala', 4.5, 100, { unit: 'PC', mrp: 5 });
  const everyday = await createProduct(f.owner, 'Everyday', 200, 10, { unit: 'PC', mrp: 215 });
  const kitKat = await createProduct(f.owner, 'Kit Kat', 9, 100, { unit: 'BOX', mrp: 10 });
  await f.owner.post('/suppliers', { name: 'Shree Sai C47' });

  // What the server answers for the bill (OwnNamesPurchaseReadTest): a choice, a match to check, a plain match.
  const read = JSON.stringify({
    uploadId: 'c47-stub', alreadyImported: null,
    preview: {
      target: 'PURCHASE_LINES', suggestedTarget: 'PURCHASE_LINES', fileName: 'nestle-ssd-1187.pdf', format: 'PDF', kind: 'TABLE', docKind: 'INVOICE',
      pages: 1, pagesRead: 1, fields: [], mapping: { columns: [], missing: [] }, headingsSeen: [], titles: [],
      header: { party: 'Shree Sai C47', invoiceNumber: 'SSD/1187', date: null, total: null },
      rows: [
        { row: 0, page: 1, status: 'OK', raw: [], match: null,
          values: { name: 'MAGGI 2MIN MASALA NOODLES 5/- 32G 96X', short_name: 'Maggi', qty: 10, rate: 4.2, mrp: 5,
            choices: [{ id: noodles.id, name: 'Maggi' }, { id: masala.id, name: 'Maggi Masala' }] },
          notes: ['Could be Maggi or Maggi Masala: pick one'] },
        { row: 1, page: 1, status: 'OK', raw: [], match: { id: everyday.id, name: 'Everyday', score: 1 },
          values: { name: 'EVERYDAY DAIRY WHITENER 400G POUCH', short_name: 'Everyday', qty: 2, rate: 186, mrp: 215, check_match: true },
          notes: ['Matched to Everyday by part of its name: check it\'s this item'] },
        { row: 2, page: 1, status: 'OK', raw: [], match: { id: kitKat.id, name: 'Kit Kat', score: 1 },
          values: { name: 'KIT KAT 2F MINI 24(12x2.1g) IN', short_name: 'Kit Kat', qty: 24, rate: 8.2, mrp: 10 }, notes: [] },
      ],
      counts: { ok: 3, check: 0, unread: 0 }, canImport: true, notes: [],
    },
  });

  const browser = await launch();
  const problems = [];
  const seen = {};
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.route(/\/api\/v1\/imports\/read(\?|$)/, (route) => route.fulfill({ status: 200, contentType: 'application/json', body: read }));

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
      await sleep(800);
    };
    const footer = async () => (await page.locator('body').innerText()).split('\n')
      .find((l) => /Pick the product|Check the product|Type the|Pick a supplier|Pick the godown|need a product/i.test(l)) ?? null;
    const save = page.getByRole('button', { name: 'Save purchase' });

    // 1. Both asked; Save waits.
    await openReview();
    const choices = page.getByTestId('inventory-line-choices-0');
    seen.choices = await choices.isVisible() ? await choices.innerText() : null;
    if (!seen.choices || !/Which one\?/.test(seen.choices) || !/Maggi Masala/.test(seen.choices) || !/New product/.test(seen.choices)) {
      problems.push(`row 1 doesn't ask which one (${seen.choices})`);
    }
    const check = page.getByTestId('inventory-line-match-check-1');
    seen.check = await check.isVisible() ? await check.innerText() : null;
    if (!seen.check || !seen.check.includes('Bill says EVERYDAY DAIRY WHITENER 400G POUCH: is it this?')) problems.push(`row 2 doesn't ask to check (${seen.check})`);
    if (await page.getByTestId('inventory-line-match-check-2').count()) problems.push('row 3 (a plain match) asks to check');
    seen.footer1 = await footer();
    if (!/Pick the product on 1 line/.test(seen.footer1 ?? '')) problems.push(`the footer doesn't say to pick (${seen.footer1})`);
    seen.saveEnabled1 = await save.isEnabled();
    if (seen.saveEnabled1) problems.push('Save is on while a line asks which one');
    await shot(page, 'c47-asks');

    // 2. New product settles the choice (nothing saved); then a fresh review.
    await page.getByTestId('inventory-line-choice-new-0').click();
    await sleep(300);
    if (await page.getByTestId('inventory-line-choices-0').count()) problems.push('New product left the question up');
    // Row 1 is now a new product (its sale price is asked first); row 2 still asks to be checked.
    seen.footer2 = await footer();
    if (!(await page.getByTestId('inventory-line-match-check-1').isVisible())) problems.push('after New product, row 2 no longer asks to be checked');
    if (await save.isEnabled()) problems.push('Save is on while row 2 is still to check');
    await page.keyboard.press('Escape');
    await sleep(500);
    const discard = page.getByRole('button', { name: /Discard|Leave|Close without/i });
    if (await discard.count()) await discard.first().click().catch(() => {});

    // 3. Pick Maggi Masala, It's right, save.
    await openReview();
    await page.getByTestId('inventory-line-choice-0-1').click();
    await sleep(500);
    seen.row1After = await page.getByLabel('Item name, row 1').count() ? 'new' : 'matched';
    if (await page.getByTestId('inventory-line-choices-0').count()) problems.push('picking Maggi Masala left the question up');
    await page.getByTestId('inventory-line-match-ok-1').click();
    await sleep(300);
    if (await page.getByTestId('inventory-line-match-check-1').count()) problems.push("It's right left the check up");
    seen.footer3 = await footer();
    seen.saveEnabled3 = await save.isEnabled();
    if (!seen.saveEnabled3) {
      problems.push(`Save stays off after both are settled (${seen.footer3})`);
    } else {
      const stockBefore = Number(sql(`select stock_quantity from products where id=${noodles.id}`));
      const [res] = await Promise.all([
        page.waitForResponse((x) => new URL(x.url()).pathname === '/api/v1/purchases' && x.request().method() === 'POST', { timeout: 15000 }),
        save.click(),
      ]);
      seen.saveStatus = res.status();
      const saved = await res.json().catch(() => ({}));
      seen.items = sql(`select p.name || ':' || pi.quantity from purchase_items pi join products p on p.id=pi.product_id where pi.purchase_id=${Number(saved.id) || 0} order by pi.id`)
        .split('\n').filter(Boolean);
      const want = ['Maggi Masala:10', 'Everyday:2', 'Kit Kat:24'];
      if (seen.saveStatus >= 300) problems.push(`Save purchase answered ${seen.saveStatus}`);
      else if (JSON.stringify(seen.items.map((s) => s.replace(/\.0+$/, '').replace(/\.000$/, ''))) !== JSON.stringify(want)) {
        problems.push(`the purchase bought ${seen.items.join(', ')}, not ${want.join(', ')}`);
      }
      seen.noodlesStock = { before: stockBefore, after: Number(sql(`select stock_quantity from products where id=${noodles.id}`)) };
      if (seen.noodlesStock.after !== stockBefore) problems.push('the Maggi noodles stock changed');
    }
    await shot(page, 'c47-saved');
  } finally {
    await browser.close();
  }

  verdict(ID, problems.length === 0, problems.length === 0
    ? 'The review asked "Which one? Maggi · Maggi Masala · New product" for the noodles line and "Bill says EVERYDAY DAIRY WHITENER 400G POUCH: is it this?" for Everyday, with Save off until both were settled; New product settled the question; picking Maggi Masala and It\'s right let Save purchase buy 10 Maggi Masala, 2 Everyday and 24 Kit Kat, the Maggi noodles\' stock untouched.'
    : problems.join('; '), seen);
});
