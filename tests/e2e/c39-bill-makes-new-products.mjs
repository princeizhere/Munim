// C39: Update Inventory from Bill makes the products a bill has that the firm doesn't (owner, 3 Nov 2026:
// found on the bill, add stock; not found, make the product), the client against the real server.
//
// A firm with no products at all reads the Tally invoice PDF (DDS/2289/2026-27, 13 item lines; the
// server's own fixture, read by the real /imports/read, nothing stubbed) on Inventory's Update Inventory
// (since 8 Nov 2026 the Bulk Import button there; an invoice opens the Update Inventory review, a table).
// The PDF is read by the AI (only a Tally XML has an exact reader since 8 Nov 2026), so this check needs a
// server with an AI key; with none it stops at once with ERROR "the AI read is off on this server".
// Correct behaviour asserted:
//   a. Every one of the 13 lines is a "New" row with its name, unit and cost filled in; the footer reads
//      "13 new products · 0 existing · 0 skipped" and Save purchase is enabled (supplier DDS picked).
//   b. The review marks the 13 lines New before saving; saving makes exactly 13 products, each with
//      the bill's quantity as stock and the bill's cost as its cost price, one purchase of 13 lines, and
//      the supplier's due is the purchase's total.
//   c. The same bill again: all 13 lines auto-matched to those products ("In Munim"); saving adds the
//      stock again (each product's stock doubled) and makes no product.
import path from 'node:path';
import { createFirm, DIR, launch, newContext, run, shot, signIn, sleep, verdict, WEB, chooseImportFiles, typeMissingMrps } from './lib.mjs';

const ID = 'C39';
const PDF = path.join(DIR, '../../server/src/test/resources/imports/universal/tally-invoice-dds-2289.pdf');

await run(ID, async () => {
  const f = await createFirm('c39');
  const supplier = await f.owner.post('/suppliers', { name: 'DDS' });
  const list = (x) => (Array.isArray(x) ? x : x?.content ?? []);
  const products = async () => list(await f.owner.get('/products?page=0&size=100'));

  const browser = await launch();
  const details = {};
  const problems = [];
  const expect = (ok, what) => { if (!ok) problems.push(what); };
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    const before = await products();
    details.productsBefore = before.length;

    const dialog = page.locator('[role="dialog"]', { hasText: 'Update Inventory from Bill' });
    const save = dialog.getByTestId('inventory-bill-save');
    /** Picks DDS as the supplier unless the invoice already did (a name it doesn't know would be a new supplier). */
    const pickSupplier = async () => {
      const picker = dialog.getByRole('button', { name: 'Select supplier' });
      const auto = await picker.getByText('DDS', { exact: true }).waitFor({ timeout: 3000 }).then(() => true, () => false);
      if (!auto) {
        await picker.click();
        await page.getByText('DDS', { exact: true }).last().click();
      }
    };
    /** Update Inventory on Inventory reads the bill: the review's header, its rows and its footer counts. */
    const readBill = async (tag) => {
      await page.goto(`${WEB}/inventory`);
      await chooseImportFiles(page, PDF); // the import sheet opens first since 11 Nov 2026
      // The same file a second time asks first; go on.
      const again = page.getByTestId('bulk-import-already-continue');
      // Since 8 Nov 2026 only a Tally XML has an exact reader: this PDF is read by the AI, so a server
      // with no AI key answers at once (400, "…isn't working right now"); say so instead of waiting.
      const aiOff = page.getByText(/isn't working right now/).first();
      await Promise.race([
        again.waitFor({ timeout: 60000 }).then(() => again.click()),
        dialog.getByText(/Review \d+ items?/).first().waitFor({ timeout: 60000 }),
        aiOff.waitFor({ timeout: 60000 }).then(async () => {
          throw new Error(`the AI read is off on this server (no AI key for AI_PROVIDER): "${(await aiOff.innerText()).trim()}"`);
        }),
      ]);
      await dialog.getByText(/Review \d+ items?/).first().waitFor({ timeout: 60000 });
      await pickSupplier();
      // The invoice gives no MRP: typed for each line marked "MRP needed" (since 13 Nov 2026 a bill's
      // products need one). The second read finds them in Munim with that MRP, so types none.
      const mrpsTyped = await typeMissingMrps(dialog);
      await sleep(300);
      await shot(page, `c39-${tag}-review`);
      const newRows = dialog.getByTestId('inventory-line-new');
      return {
        header: (await dialog.locator('p').first().innerText()).trim(),
        counts: (await dialog.getByTestId('inventory-review-counts').innerText()).trim(),
        newLines: await newRows.count(),
        existing: await dialog.getByTestId('inventory-line-existing').count(),
        // Each new row: its name (the Item name input), unit (the Unit input; blank saves as its placeholder PC)
        // and cost (the Cost price input), and its status label ("New").
        names: await newRows.evaluateAll((rs) => rs.map((r) => r.querySelector('[data-testid^="inventory-line-name-"]')?.value.trim() ?? '')),
        units: await newRows.evaluateAll((rs) => rs.map((r) => { const u = r.querySelector('[data-testid^="inventory-line-unit-"]'); return (u?.value.trim() || u?.placeholder) ?? ''; })),
        labels: await newRows.evaluateAll((rs) => rs.map((r) => r.cells[0]?.innerText.replace(/\s+/g, ' ').trim() ?? '')),
        costs: await dialog.getByLabel(/^Cost price, row/).evaluateAll((is) => is.map((i) => i.value)),
        saveEnabled: await save.isEnabled(),
        mrpsTyped,

      };
    };
    /** Save purchase; the dialog closes. */
    const saveBill = async (tag) => {
      await shot(page, `c39-${tag}-save`);
      await save.click();
      await dialog.waitFor({ state: 'hidden', timeout: 20000 });
      await sleep(500);
    };

    // ── a. First read: every line a new product
    const a = await readBill('a');
    details.first = { ...a, names: a.names.slice(0, 3), units: a.units.slice(0, 3), costs: a.costs.slice(0, 3), labels: a.labels.slice(0, 3) };
    expect(a.newLines === 13 && a.existing === 0, `a: 13 lines as new products (${a.newLines} new, ${a.existing} existing)`);
    expect(a.names.some((n) => n.startsWith('PLASTO PVC TEE 110MM')), `a: the TEE line is a new product (${a.names[0]})`);
    expect(a.names.length === 13 && a.names.every((n) => n && n !== 'Name needed') && a.units.every((u) => u) && a.costs.length === 13 && a.costs.every((c) => Number(c) > 0),
      `a: names, units and costs filled in (${JSON.stringify({ names: a.names.slice(0, 2), units: a.units.slice(0, 2), costs: a.costs.slice(0, 2) })})`);
    expect(a.counts === '13 new products · 0 existing · 0 skipped', `a: footer counts (${a.counts})`);
    expect(a.saveEnabled, 'a: Save purchase enabled');

    // ── b. The review marks them New (PR #55 dropped the separate "N new products will be added" list);
    //    saving makes 13 products with stock and cost
    await saveBill('b');
    const made = (await products()).filter((p) => !before.some((b) => b.id === p.id));
    const purchases = list(await f.owner.get('/purchases?page=0&size=5'));
    const first = purchases[0];
    const lineOf = (p) => (first?.items ?? []).find((i) => (i.product?.id ?? i.productId) === p.id);
    details.saved = {
      products: made.length, purchases: purchases.length, lines: first?.items?.length,
      sample: made.slice(0, 3).map((p) => ({ name: p.name, stock: p.stockQuantity, cost: p.costPrice, unit: p.unit, incomplete: p.incomplete })),
    };
    expect(a.labels.length === 13 && a.labels.every((l) => /\bNew$/.test(l)), `b: the review marks the 13 lines New (${JSON.stringify(a.labels.slice(0, 2))})`);
    expect(made.length === 13, `b: 13 products made (${made.length})`);
    expect(purchases.length === 1 && first.items?.length === 13, `b: one purchase of 13 lines (${purchases.length}, ${first?.items?.length})`);
    expect(made.every((p) => lineOf(p) && Number(p.stockQuantity) === Number(lineOf(p).quantity) && Number(p.stockQuantity) > 0),
      'b: each product\'s stock is its line\'s quantity');
    expect(made.every((p) => lineOf(p) && Number(p.costPrice) === Number(lineOf(p).costPrice) && Number(p.costPrice) > 0),
      'b: each product\'s cost is its line\'s cost');
    const due = (await f.owner.get(`/suppliers/${supplier.id}`))?.totalDue;
    details.saved.due = due;
    details.saved.total = first?.totalAmount;
    expect(Number(due) > 0 && Number(due) === Number(first?.totalAmount), `b: the supplier's due is the purchase total (${due} vs ${first?.totalAmount})`);

    // ── c. The same bill again: all matched, stock added again, nothing made
    const stockBefore = new Map(made.map((p) => [p.id, Number(p.stockQuantity)]));
    const c = await readBill('c');
    details.second = { header: c.header, counts: c.counts, newLines: c.newLines, existing: c.existing, saveEnabled: c.saveEnabled };
    expect(c.existing === 13 && c.newLines === 0, `c: all 13 lines auto-matched (${c.header}; ${c.counts})`);
    expect(c.counts === '0 new products · 13 existing · 0 skipped', `c: footer counts (${c.counts})`);
    // Prices: a matched line keeps the bill's price as read.
    expect(c.saveEnabled, 'c: Save purchase enabled');
    if (c.saveEnabled) {
      await saveBill('c');
      const after = await products();
      details.second.productsAfter = after.length;
      expect(after.length === 13, `c: no product made the second time (${after.length})`);
      expect(after.every((p) => Number(p.stockQuantity) === 2 * (stockBefore.get(p.id) ?? NaN)), 'c: each product\'s stock doubled');
      const purchases2 = list(await f.owner.get('/purchases?page=0&size=5'));
      expect(purchases2.length === 2 && purchases2[0].items?.length === 13, `c: a second purchase of 13 lines (${purchases2.length})`);
    }
    await ctx.close();
  } finally {
    await browser.close();
  }

  verdict(ID, problems.length === 0,
    problems.length === 0
      ? 'A firm with no products read the Tally invoice PDF on Update Inventory: all 13 lines were New rows with name, unit and cost from the bill, the footer counted 13 new · 0 existing · 0 skipped and Save purchase was enabled; the review marked them New, and saving made exactly 13 products with the bill\'s quantity as stock and its cost, one purchase of 13 lines, the supplier owed its total. The same bill again auto-matched all 13 and doubled their stock, making no product.'
      : `Wrong: ${problems.join('; ')}`,
    details);
});
