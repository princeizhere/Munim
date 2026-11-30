// CR-F4-4 (Codex review of the fixes, 4 Nov 2026): with one warehouse chosen, every list reply put its
// warehouse counts over the kept ones. A list read sent before a Quick Adjust (20 in stock) but
// answered after it (5) put 20 back, and with the page's products unchanged nothing read it again.
//
// Correct behaviour asserted: the main warehouse is chosen (its list reply held after reading 20),
// Quick Adjust sets 5, then the held reply arrives: the row still shows 5.
import {
  WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep,
} from './lib.mjs';

const ID = 'CR-F4-4';

await run(ID, async () => {
  const f = await createFirm('crf44');
  const oil = await createProduct(f.owner, 'Mustard Oil 1L', 100, 20);
  await f.owner.post('/warehouses', { name: 'Back Godown F44' });
  const main = (await f.owner.get('/warehouses')).find((w) => w.isDefault ?? w.default ?? w.defaultWarehouse);

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    const stockRead = page.waitForResponse((r) => r.url().includes('/api/v1/inventory/warehouse-stock') && r.request().method() === 'GET', { timeout: 15000 }).catch(() => null);
    await page.goto(WEB + '/inventory');
    await page.getByRole('button', { name: `Quick adjust ${oil.name}` }).waitFor();
    await stockRead;
    await sleep(1000);

    // The main warehouse's list: read now (20), answered only after the adjust.
    let release;
    const held = new Promise((r) => { release = r; });
    let listRead = null;
    let heldOnce = false;
    await page.route((u) => u.pathname === '/api/v1/inventory' && u.searchParams.get('warehouseId') === String(main.id), async (route) => {
      if (heldOnce) return route.continue();
      heldOnce = true;
      const resp = await route.fetch();
      listRead = (await resp.json()).content?.find((p) => p.id === oil.id)?.warehouseQuantity;
      await held;
      await route.fulfill({ response: resp });
    });
    await page.getByRole('button', { name: 'Filter by warehouse' }).click();
    await page.getByRole('option', { name: main.name, exact: true }).click();
    for (let i = 0; i < 50 && listRead == null; i++) await sleep(100);

    await page.getByRole('button', { name: `Quick adjust ${oil.name}` }).click();
    const counted = page.getByLabel('Counted stock');
    await counted.waitFor();
    await sleep(800);
    await counted.fill('5');
    await counted.blur();
    const adjusted = page.waitForResponse((r) => r.url().includes('/api/v1/inventory/adjust') && r.request().method() !== 'GET', { timeout: 10000 }).catch(() => null);
    await page.getByRole('button', { name: 'Save', exact: true }).click();
    await adjusted;
    // The re-read after the adjust is done before the old reply lands.
    await page.waitForResponse((r) => r.url().includes('/api/v1/inventory/warehouse-stock?') && r.request().method() === 'GET', { timeout: 5000 }).catch(() => null);
    await sleep(800);
    release();
    await sleep(1500);
    const qtyCell = page.locator('div.text-center').filter({ hasText: /^\s*[\d.,]+\s*PC\s*$/ }).first();
    const shown = (await qtyCell.innerText()).trim().split(/\s+/)[0];
    const server = (await f.owner.get('/inventory/warehouse-stock?productIds=' + oil.id)).find((r) => r.warehouseId === main.id)?.quantity;
    await shot(page, 'cr-f4-4-inventory-stale-list');
    const correct = Number(shown) === 5 && Number(server) === 5;
    verdict(ID, correct,
      correct
        ? 'The list reply read before the adjust (20) arrived after it: the row still shows 5.'
        : `After Quick Adjust to 5 (server ${server}) and the older list reply (${listRead}), the row shows ${shown}.`,
      { listRead, shown, server });
  } finally {
    await browser.close();
  }
});
