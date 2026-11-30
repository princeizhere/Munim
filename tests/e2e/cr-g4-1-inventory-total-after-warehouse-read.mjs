// CR-G4-1 (third Codex review of the fixes, 4 Nov 2026): one freshness stamp served both a product's
// warehouse counts and its total. After a change that re-reads the list and the warehouses, a
// warehouses read sent after the list read but answered first stamped the product newer, so the
// list's fresh total was thrown away: stock raised 20 → 25 still showed 20 under All warehouses.
//
// Correct behaviour asserted: Oil is raised to 25 (elsewhere), another product is deleted here (list
// and warehouses read again), the list reply is held until the warehouses reply is in: Oil shows 25.
import {
  WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep,
} from './lib.mjs';

const ID = 'CR-G4-1';

await run(ID, async () => {
  const f = await createFirm('crg41');
  const oil = await createProduct(f.owner, 'Mustard Oil 1L', 100, 20);
  const sugar = await createProduct(f.owner, 'Sugar 1kg', 45, 10);

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    const stockRead = page.waitForResponse((r) => r.url().includes('/api/v1/inventory/warehouse-stock') && r.request().method() === 'GET', { timeout: 15000 }).catch(() => null);
    await page.goto(WEB + '/inventory');
    await page.getByRole('button', { name: `Quick adjust ${oil.name}` }).waitFor();
    await stockRead;
    await sleep(800);

    // Another counter adds 5 to Oil (20 → 25).
    await f.owner.post('/inventory/adjust', { productId: oil.id, quantityChange: 5, reason: 'Purchase' });

    // The list read after the delete: answered only after the warehouses read that follows it.
    let release;
    const held = new Promise((r) => { release = r; });
    let listRead = null;
    let heldOnce = false;
    await page.route((u) => u.pathname === '/api/v1/inventory', async (route) => {
      if (heldOnce || route.request().method() !== 'GET') return route.continue();
      heldOnce = true;
      const resp = await route.fetch();
      listRead = (await resp.json()).content?.find((p) => p.id === oil.id)?.stockQuantity;
      await held;
      await route.fulfill({ response: resp });
    });
    const whRead = page.waitForResponse((r) => r.url().includes('/api/v1/inventory/warehouse-stock?') && r.request().method() === 'GET', { timeout: 10000 }).catch(() => null);
    await page.getByRole('button', { name: `Delete ${sugar.name}` }).click();
    await page.getByRole('button', { name: 'Confirm Delete' }).click();
    await whRead;
    for (let i = 0; i < 50 && listRead == null; i++) await sleep(100);
    await sleep(800);
    release();
    await sleep(1500);

    const row = page.locator('div[style*="grid-template-columns"]').filter({ hasText: oil.name }).first();
    const shown = (await row.locator(':scope > div').nth(2).innerText()).trim().split(/\s+/)[0];
    const server = (await f.owner.get('/inventory?page=0&size=20')).content?.find((p) => p.id === oil.id)?.stockQuantity;
    await shot(page, 'cr-g4-1-inventory-total-after-warehouse-read');
    const correct = Number(shown) === 25 && Number(server) === 25;
    verdict(ID, correct,
      correct
        ? 'The list reply (25) landed after the warehouses reply: the All-warehouses row shows 25.'
        : `Stock raised to 25 (server ${server}, list read ${listRead}); after the warehouses reply came first the row shows ${shown}.`,
      { listRead, shown, server });
  } finally {
    await browser.close();
  }
});
