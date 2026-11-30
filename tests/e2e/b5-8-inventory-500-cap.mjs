// B5-8: the Inventory page loads only the first 500 products (getStock(0, 500)); the SKU count,
// valuation and search are all worked out from that one page.
//
// Correct behaviour asserted (525 products): Total SKU Count shows 525, and searching for the
// product that sorts last ("Zz Target Basmati", #525 by name) finds it.
import {
  WEB, createFirm, createProduct, pool, launch, newContext, signIn, shot, verdict, run, sleep, sql,
} from './lib.mjs';

const ID = 'B5-8';
const FILLERS = 524;

await run(ID, async () => {
  const f = await createFirm('b58');
  const t0 = Date.now();
  await pool([...Array(FILLERS).keys()], 10, (i) =>
    createProduct(f.owner, `Inv Item ${String(i + 1).padStart(3, '0')}`, 50, 40));
  const target = await createProduct(f.owner, 'Zz Target Basmati', 120, 40);
  const seedMs = Date.now() - t0;
  const total = (await f.owner.get('/inventory?page=0&size=1')).totalElements;
  const dbCount = Number(sql(`select count(*) from products where shop_id=${f.shopId} and is_active`));
  const dbValuation = Number(sql(`select coalesce(sum(stock_quantity*cost_price),0) from products where shop_id=${f.shopId} and is_active`));

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    const [invResp] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/v1/inventory?') && r.request().method() === 'GET'),
      page.goto(WEB + '/inventory'),
    ]);
    const invUrl = new URL(invResp.url());
    const loadedCount = (await invResp.json()).content.length;
    const skuLabel = page.getByText('Total SKU Count', { exact: true });
    await skuLabel.waitFor();
    await sleep(500);
    const skuShown = (await skuLabel.locator('xpath=following-sibling::div[1]').innerText()).trim();
    const valuationShown = (await page.getByText('Valuation', { exact: true }).locator('xpath=following-sibling::div[1]').innerText()).trim();
    await page.getByPlaceholder('Search inventory by name, SKU, or category...').fill('Zz Target');
    await sleep(600);
    const found = await page.getByText('Zz Target Basmati').count();
    const emptyText = await page.getByText(/No (products|items)/i).allInnerTexts().catch(() => []);
    await shot(page, 'b5-8-inventory-500-cap');

    const details = {
      seededProducts: total,
      dbActiveProducts: dbCount,
      seedMs,
      inventoryRequest: `${invUrl.pathname}?${invUrl.searchParams.toString()}`,
      productsInResponse: loadedCount,
      totalSkuCountShown: skuShown,
      valuationShown,
      dbValuation: `Rs. ${dbValuation.toLocaleString('en-IN', { minimumFractionDigits: 2 })}`,
      searchZzTargetFound: found > 0,
      searchEmptyState: emptyText,
      targetProductId: target.id,
    };
    const correct = skuShown.replace(/,/g, '') === String(total) && found > 0;
    verdict(ID, correct,
      correct
        ? `Inventory shows all ${total} SKUs and finds the last product.`
        : `With ${total} products the page requested size=${invUrl.searchParams.get('size')}, shows Total SKU Count ${skuShown}, and a search for "Zz Target" finds ${found ? 'it' : 'nothing'}; valuation ${valuationShown} vs DB Rs. ${dbValuation.toLocaleString('en-IN', { minimumFractionDigits: 2 })}.`,
      details);
  } finally {
    await browser.close();
  }
});
