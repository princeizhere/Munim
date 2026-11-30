// AS-7: the billing draft doesn't keep where a line's stock comes from. The original finding
// (25 Oct 2026): PersistedBill had no dispatchWarehouseId, so a draft came back on the default
// warehouse and Save took stock from it. "Dispatch from" went on 30 Oct 2026: a line ticked
// "Packed at shop" now comes out of the firm's Shop (its counter stock), and the server picks a
// godown for the others. The same finding, re-aimed: the draft must keep the tick.
//
// Scenario: Main Godown (default) and the firm's Shop, holding 50 Parle-G moved there. Add
// Parle-G x2, tick "Packed at shop", go to Inventory through the sidebar and back to Billing, Save.
//
// Correct behaviour asserted: after coming back the line is still ticked, the POST /bills line
// carries fromShop: true, and the Shop's stock is the one that drops (by 2), not Main Godown's.
import { createFirm, createProduct, launch, shot, verdict, run, sleep, until, sql, openPayment } from '../lib.mjs';
import { openBilling, cartLines } from './common.mjs';

const ID = 'AS-7';

await run(ID, async () => {
  const f = await createFirm('as7');
  // New firms start with only the Shop (4 Nov 2026): a Main Godown, made the default, as before.
  const mainGodown = await f.owner.post('/warehouses', { name: 'Main Godown' });
  await f.owner.patch(`/warehouses/${mainGodown.id}/default`);
  const parle = await createProduct(f.owner, 'Parle-G 100g', 10, 200);
  const warehouses = await f.owner.get('/warehouses');
  const main = warehouses.find((w) => w.isDefault);
  const shop = warehouses.find((w) => w.isShop);
  if (!shop) throw new Error('The firm has no Shop warehouse');
  await f.owner.post('/inventory/transfer', { fromWarehouseId: main.id, toWarehouseId: shop.id, items: [{ productId: parle.id, quantity: 50 }] });
  const stock = () => Object.fromEntries(sql(`select w.name, s.quantity from warehouse_stock s join warehouses w on w.id=s.warehouse_id where s.product_id=${parle.id} order by w.name`)
    .split('\n').filter(Boolean).map((l) => l.split('|')).map(([n, q]) => [n, Number(q)]));
  const stockBefore = stock();

  const browser = await launch();
  try {
    const { page } = await openBilling(browser, f, { waitFor: /Parle-G 100g/ });
    const card = page.getByRole('button', { name: /Parle-G 100g/ });
    await card.click();
    await card.click();
    await until(async () => (await cartLines(page))[0]?.qty === '2', 5000, 'Parle-G x2');
    const tick = page.getByLabel('Packed at shop: Parle-G 100g');
    await tick.check();
    const tickedBefore = await tick.isChecked();

    // Leave for Inventory and come back (sidebar links: client-side navigation).
    await page.locator('a[href="/inventory"]').first().click();
    await page.waitForURL((u) => u.pathname === '/inventory');
    await sleep(800);
    await page.locator('a[href="/billing"]').first().click();
    await page.waitForURL((u) => u.pathname === '/billing');
    await page.getByRole('button', { name: /Parle-G 100g/ }).first().waitFor();
    await sleep(500);
    const cartBack = await cartLines(page);
    const tickedAfterReturn = await tick.isChecked();
    await shot(page, 'as-7-draft-warehouse');

    await openPayment(page); // Save Bill is in the Payment sheet since 11 Nov 2026
    const [req] = await Promise.all([
      page.waitForRequest((r) => r.method() === 'POST' && /\/api\/v1\/bills$/.test(new URL(r.url()).pathname)),
      page.getByRole('button', { name: /Save Bill/ }).click(),
    ]);
    const body = req.postDataJSON();
    const resp = await (await req.response()).json();
    await sleep(500);
    const stockAfter = stock();
    const line = body.items?.find((i) => i.productId === parle.id);

    const correct = tickedAfterReturn && line?.fromShop === true
      && stockAfter[shop.name] === stockBefore[shop.name] - 2 && stockAfter[main.name] === stockBefore[main.name];
    verdict(ID, correct,
      correct
        ? 'The restored draft kept "Packed at shop" ticked, and the bill took the stock from the Shop.'
        : `Ticked "Packed at shop" (${tickedBefore}) before leaving; after coming back the draft (${cartBack.map((l) => `${l.name} x${l.qty}`).join(', ')}) shows it ${tickedAfterReturn ? 'ticked' : 'unticked'} and Save sent fromShop=${line?.fromShop}, so stock went ${main.name} ${stockBefore[main.name]}->${stockAfter[main.name]}, ${shop.name} ${stockBefore[shop.name]}->${stockAfter[shop.name]}. Expected the tick kept and the Shop's stock to drop by 2.`,
      {
        warehouses: { main: main.id, shop: shop.id }, tickedBefore, cartAfterReturn: cartBack, tickedAfterReturn,
        postedLine: line ?? null, billNumber: resp.billNumber, stockBefore, stockAfter,
      });
  } finally {
    await browser.close();
  }
});
