// AS-17 (browser half): editing a product's selling price from Inventory wipes its company,
// barcode and wholesale price. The Inventory edit form never loads those fields
// (InventoryPage.tsx:260-271), so PUT /products/{id} goes out without them, and
// ProductService.update:125-128 assigns them unconditionally (null). The Products page form
// keeps company but also leaves out barcode and wholesale price (ProductsPage.tsx:182-194).
//
// Scenario: two products made with company "Nestlé", a barcode and a wholesale price.
//  (a) Inventory -> Edit -> selling price 14 -> 15 -> Save.
//  (b) Products  -> Edit -> selling price 14 -> 15 -> Save.
//
// Correct behaviour asserted: after each save, company, barcode and wholesale price are unchanged.
import { WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep } from '../lib.mjs';

const ID = 'AS-17';
const FIELDS = ['company', 'barcode', 'wholesalePrice'];
const pick = (p) => Object.fromEntries(['sellingPrice', ...FIELDS].map((k) => [k, p[k] ?? null]));

async function editPrice(page, path, name) {
  await page.goto(WEB + path);
  await page.getByRole('button', { name: `Edit ${name}` }).first().click();
  const dialog = page.locator('[role="dialog"]');
  await dialog.getByText('Edit Product').waitFor();
  const price = dialog.locator('div:has(> label:text-is("Selling Price")) > input');
  await price.fill('15');
  const [req] = await Promise.all([
    page.waitForRequest((r) => r.method() === 'PUT' && /\/api\/v1\/products\/\d+$/.test(new URL(r.url()).pathname)),
    dialog.getByRole('button', { name: 'Update Product' }).click(),
  ]);
  const res = await req.response();
  await sleep(500);
  return { body: req.postDataJSON(), status: res.status() };
}

await run(ID, async () => {
  const f = await createFirm('as17');
  const extra = { company: 'Nestlé', wholesalePrice: 12 };
  const inv = await createProduct(f.owner, 'Maggi 70g', 14, 10, { ...extra, barcode: '8901058000016' });
  const prod = await createProduct(f.owner, 'KitKat 4F', 14, 10, { ...extra, barcode: '8901058000023' });
  const invBefore = pick(await f.owner.get(`/products/${inv.id}`));
  const prodBefore = pick(await f.owner.get(`/products/${prod.id}`));

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);

    const a = await editPrice(page, '/inventory', 'Maggi 70g');
    await shot(page, 'as-17a-inventory-edit');
    const invAfter = pick(await f.owner.get(`/products/${inv.id}`));

    const b = await editPrice(page, '/products', 'KitKat 4F');
    await shot(page, 'as-17b-products-edit');
    const prodAfter = pick(await f.owner.get(`/products/${prod.id}`));

    const lost = (before, after) => FIELDS.filter((k) => String(before[k]) !== String(after[k]));
    const lostInv = lost(invBefore, invAfter);
    const lostProd = lost(prodBefore, prodAfter);
    const correct = lostInv.length === 0 && lostProd.length === 0;
    verdict(ID, correct,
      correct
        ? 'Company, barcode and wholesale price survived both edits.'
        : `(a) Inventory edit of the selling price sent ${JSON.stringify(Object.fromEntries(FIELDS.map((k) => [k, a.body[k] ?? '(absent)'])))} and cleared ${lostInv.join(', ') || 'nothing'} (before ${JSON.stringify(invBefore)}, after ${JSON.stringify(invAfter)}). `
          + `(b) Products edit cleared ${lostProd.join(', ') || 'nothing'} (after ${JSON.stringify(prodAfter)}). Expected all three unchanged.`,
      {
        inventoryEdit: { putBody: a.body, status: a.status, before: invBefore, after: invAfter, cleared: lostInv },
        productsEdit: { putBody: b.body, status: b.status, before: prodBefore, after: prodAfter, cleared: lostProd },
      });
  } finally {
    await browser.close();
  }
});
