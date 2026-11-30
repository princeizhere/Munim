// AS-19 (browser half): the Inventory "Edit Product" form lets you change Stock Quantity and
// sends it (InventoryPage.tsx:725-731, PUT /products/{id} with stockQuantity), but
// ProductService.update never reads stockQuantity, so the save "succeeds" and stock stays.
//
// Scenario: product with 10 in stock -> Inventory -> Edit -> Stock Quantity 20 -> Update Product.
//
// Correct behaviour asserted: either the field can't be edited (read-only / disabled), or
// after the save the product's stock is 20 (API, DB and the Inventory row).
import { WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep, sql } from '../lib.mjs';

const ID = 'AS-19';

await run(ID, async () => {
  const f = await createFirm('as19');
  const p = await createProduct(f.owner, 'Maggi 70g', 14, 10);

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/inventory');
    await page.getByRole('button', { name: 'Edit Maggi 70g' }).click();
    const dialog = page.locator('[role="dialog"]');
    await dialog.getByText('Edit Product').waitFor();
    const stockBox = dialog.locator('div:has(> label:text-is("Stock Quantity")) > input');
    const editable = await stockBox.isEditable();
    const shownBefore = await stockBox.inputValue();
    let body = null;
    let status = null;
    if (editable) {
      await stockBox.fill('20');
      const [req] = await Promise.all([
        page.waitForRequest((r) => r.method() === 'PUT' && /\/api\/v1\/products\/\d+$/.test(new URL(r.url()).pathname)),
        dialog.getByRole('button', { name: 'Update Product' }).click(),
      ]);
      body = req.postDataJSON();
      status = (await req.response()).status();
      await sleep(1000);
    }
    const modalClosed = (await dialog.count()) === 0;
    const errorToast = (await page.getByText(/Failed to save product/).allInnerTexts()).join(' | ');
    const apiStock = (await f.owner.get(`/products/${p.id}`)).stockQuantity;
    const dbStock = Number(sql(`select stock_quantity from products where id=${p.id}`));
    // The Inventory row (a grid of 8 cells) after the save: name, category, stock, ...
    const rowText = (await page.locator('div[style*="repeat(8"]', { hasText: 'Maggi 70g' }).first().innerText().catch(() => '')).replace(/\s+/g, ' ');
    await shot(page, 'as-19-edit-stock-ignored');

    const correct = !editable || (apiStock === 20 && dbStock === 20);
    verdict(ID, correct,
      correct
        ? (editable ? 'Stock became 20 after the edit.' : 'Stock Quantity is read-only in the edit form.')
        : `Stock Quantity was editable (${shownBefore} -> 20); PUT sent stockQuantity=${body?.stockQuantity} and got ${status}, the modal ${modalClosed ? 'closed' : 'stayed open'} with ${errorToast ? `error "${errorToast}"` : 'no error'}, but stock is still ${apiStock} (API) / ${dbStock} (DB). Expected 20, or a read-only field.`,
      { editable, shownBefore, putBody: body, status, modalClosed, errorToast: errorToast || null, apiStock, dbStock, inventoryRow: rowText });
  } finally {
    await browser.close();
  }
});
