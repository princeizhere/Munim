// C45 (22 Nov 2026): "Also sold as piece" keeps what was already in the box (owner: "if we are changing the
// UNIT to piece then its original unit should be preserved"). Bug before: an open order of "5 BOX" and a
// bill being made with "1 BOX" became 5 and 1 pieces once the product was opened into pieces.
// Correct behaviour asserted:
//   1. A bill started with 1 BOX of Surf (kept on the page), Surf then opened (1 BOX = 6 PC), the page
//      opened again: the line is still 1 BOX at the box's price ("/ BOX of 6"); saved, 6 pieces leave stock.
//   2. An order of 5 BOX of Vim, Vim then opened (1 BOX = 12 PC): Pending Orders shows it as 5 BOX at
//      Rs 120, and Create Bill loads it as 5 BOX of 12; saved, 60 pieces leave stock and the bill says 5 BOX.
import { createCustomer, createFirm, createProduct, launch, newContext, openPayment, rand, run, shot, signIn, sleep, verdict, WEB } from './lib.mjs';

const ID = 'C45';

const saveBill = async (page) => {
  await openPayment(page);
  const [resp] = await Promise.all([
    page.waitForResponse((res) => new URL(res.url()).pathname === '/api/v1/bills' && res.request().method() === 'POST',
      { timeout: 15000 }),
    page.getByRole('button', { name: 'Save Bill' }).click(),
  ]);
  return { status: resp.status(), bill: await resp.json() };
};

const priceLine = async (page, name) => {
  const box = page.getByLabel(`Quantity for ${name}`);
  await box.waitFor({ timeout: 15000 });
  const row = await box.locator('xpath=ancestor::div[contains(@class,"items-start")][1]').innerText();
  return { qty: await box.inputValue(), row: row.replace(/\s+/g, ' ') };
};

await run(ID, async () => {
  const f = await createFirm('c45');
  const r = rand();
  const surf = await createProduct(f.owner, `Surf ${r}`, 300, 10, { unit: 'BOX', mrp: 400 });
  const vim = await createProduct(f.owner, `Vim ${r}`, 120, 20, { unit: 'BOX', mrp: 150 });
  const cust = await createCustomer(f.owner, `Ravi ${r}`);
  const order = await f.owner.post('/orders', { customerId: cust.id, items: [{ productId: vim.id, quantity: 5 }] });
  const problems = [];
  const browser = await launch();
  try {
    const desk = await newContext(browser);
    const page = await desk.newPage();
    await signIn(page, f.email, f.password);

    // 1: a bill being made with 1 BOX of Surf, kept on the page while Surf is opened into pieces.
    await page.goto(`${WEB}/billing`);
    await page.getByText(surf.name, { exact: true }).first().click();
    await priceLine(page, surf.name);
    await sleep(600); // the draft is kept
    await f.owner.post(`/products/${surf.id}/open-box`, { piecesPerBox: 6 });
    await page.reload();
    const kept = await priceLine(page, surf.name).catch(() => null);
    await sleep(1500); // the kept draft's units are checked against the products
    const keptNow = await priceLine(page, surf.name).catch(() => null);
    await shot(page, 'c45-1-kept-draft');
    if (!kept || !keptNow) problems.push('1: the kept bill lost its Surf line');
    else if (keptNow.qty !== '1' || !keptNow.row.includes('Rs. 300.00 / BOX of 6')) {
      problems.push(`1: the kept Surf line reads "${keptNow.row}" (qty ${keptNow.qty}), not 1 × Rs. 300.00 / BOX of 6`);
    }
    const one = await saveBill(page);
    const surfLine = one.bill.items?.find((i) => i.productId === surf.id);
    const surfStock = (await f.owner.get(`/products/${surf.id}`)).stockQuantity;
    if (one.status !== 201) problems.push(`1: saving the bill gave ${one.status}`);
    else if (Number(surfLine?.packSize) !== 6 || Number(surfLine?.quantity) !== 1 || Number(surfStock) !== 54) {
      problems.push(`1: saved as ${surfLine?.quantity} ${surfLine?.unit} (box ${surfLine?.packSize}), stock ${surfStock} (want 1 BOX of 6, 54)`);
    }

    // 2: an order of 5 BOX of Vim, then Vim opened into pieces.
    await f.owner.post(`/products/${vim.id}/open-box`, { piecesPerBox: 12 });
    await page.goto(`${WEB}/pending-orders`);
    const view = page.getByRole('button', { name: 'View 1 item' }).first();
    await view.waitFor({ timeout: 15000 });
    await view.click();
    await sleep(800);
    const listed = (await page.locator('body').innerText()).replace(/\s+/g, ' ');
    if (!listed.includes('Rs. 120.00 × 5 BOX')) problems.push('2: Pending Orders doesn\'t show the line as Rs. 120.00 × 5 BOX');
    await shot(page, 'c45-2-pending-order');
    await page.goto(`${WEB}/pending-orders`);
    await page.getByRole('button', { name: 'Create Bill' }).first().click();
    const loaded = await priceLine(page, vim.name).catch(() => null);
    await shot(page, 'c45-2-order-in-billing');
    if (!loaded || loaded.qty !== '5' || !loaded.row.includes('Rs. 120.00 / BOX of 12')) {
      problems.push(`2: the order loaded as "${loaded?.row}" (qty ${loaded?.qty}), not 5 × Rs. 120.00 / BOX of 12`);
    }
    const two = await saveBill(page);
    const vimLine = two.bill.items?.find((i) => i.productId === vim.id);
    const vimStock = (await f.owner.get(`/products/${vim.id}`)).stockQuantity;
    const orderNow = await f.owner.get(`/orders/${order.id}`);
    if (two.status !== 201) problems.push(`2: saving the bill gave ${two.status}`);
    else if (Number(vimLine?.packSize) !== 12 || Number(vimLine?.quantity) !== 5 || vimLine?.unit !== 'BOX'
      || Number(vimStock) !== 180 || Number(two.bill.totalAmount) !== 600) {
      problems.push(`2: billed ${vimLine?.quantity} ${vimLine?.unit} (box ${vimLine?.packSize}), total ${two.bill.totalAmount}, stock ${vimStock} (want 5 BOX of 12, 600, 180)`);
    }
    if (orderNow.status !== 'BILLED') problems.push(`2: the order is ${orderNow.status} after its bill, not BILLED`);
    await desk.close();
  } finally {
    await browser.close();
  }
  verdict(ID, problems.length === 0,
    problems.length === 0
      ? 'A bill kept with 1 BOX of Surf stays 1 BOX of 6 after Surf is opened into pieces (6 pieces leave stock); an order of 5 BOX of Vim opened into 12s shows Rs 120 × 5 BOX, loads into Billing as 5 BOX of 12 and bills 60 pieces, Rs 600.'
      : problems.join('; '));
});
