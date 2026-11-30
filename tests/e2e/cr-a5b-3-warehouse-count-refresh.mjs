// CR-A5b-3: with one warehouse chosen, Inventory showed the page's kept per-warehouse count ahead of
// the fresh list's own. Those are read only when the page's products change, so after a sale on
// another counter the old count stayed on screen.
//
// Correct behaviour asserted: Inventory open (20 in the main warehouse), 15 sold elsewhere, then the
// main warehouse chosen in the filter: the row shows 5.
import {
  WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep,
} from './lib.mjs';

const ID = 'CR-A5b-3';

await run(ID, async () => {
  const f = await createFirm('cra5b3');
  const oil = await createProduct(f.owner, 'Mustard Oil 1L', 100, 20);
  await f.owner.post('/warehouses', { name: 'Back Godown A5b3' });
  const main = (await f.owner.get('/warehouses')).find((w) => w.isDefault ?? w.default ?? w.defaultWarehouse);

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    const stockRead = page.waitForResponse((r) => r.url().includes('/api/v1/inventory') && r.url().includes('warehouse') && r.request().method() === 'GET', { timeout: 15000 }).catch(() => null);
    await page.goto(WEB + '/inventory');
    await page.getByRole('button', { name: `Quick adjust ${oil.name}` }).waitFor();
    await stockRead;
    await sleep(1200);
    const qtyCell = page.locator('div.text-center').filter({ hasText: /^\s*[\d.,]+\s*PC\s*$/ }).first();
    const before = (await qtyCell.innerText()).trim().split(/\s+/)[0];

    // Another counter sells 15.
    await f.owner.post('/bills', { items: [{ productId: oil.id, quantity: 15 }], paidAmount: 1500, paymentMode: 'CASH' });

    await page.getByRole('button', { name: 'Filter by warehouse' }).click();
    const [list] = await Promise.all([
      page.waitForResponse((r) => r.url().includes(`warehouseId=${main.id}`) && r.request().method() === 'GET'),
      page.getByRole('option', { name: main.name, exact: true }).click(),
    ]);
    const fresh = (await list.json()).content?.find((p) => p.id === oil.id)?.warehouseQuantity;
    await sleep(1200);
    const after = (await qtyCell.innerText()).trim().split(/\s+/)[0];
    await shot(page, 'cr-a5b-3-warehouse-count-refresh');
    const correct = Number(after) === 5;
    verdict(ID, correct,
      correct
        ? 'After a sale elsewhere, choosing the main warehouse shows the fresh count (5).'
        : `After 15 of 20 sold elsewhere, the main warehouse row shows ${after} (list said ${fresh}).`,
      { mainWarehouse: main.name, before, freshFromList: fresh, shown: after });
  } finally {
    await browser.close();
  }
});
