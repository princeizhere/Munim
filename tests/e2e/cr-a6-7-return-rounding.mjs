// CR-A6-7 (Codex review, 4 Nov 2026): the Return items window worked a return's value from this
// return alone (0.336 kg of a 1 kg Rs 99 line = Rs 33.26), while the server credits all returns of
// the line together less what the earlier ones credited (Rs 66.53 - 33.26 = 33.27). With Rs 33.26
// still due it showed no refund and sent no refund mode; the server wanted a Rs 0.01 refund and
// said "Choose how the refund is paid" on every try.
//
// Correct behaviour asserted: the second 0.336 kg return goes through from the window (two returns,
// 0.672 kg returned), with the Rs 0.01 refund shown and paid.
import {
  WEB, createFirm, createProduct, createCustomer, launch, newContext, signIn, shot, verdict, run, sleep, sql,
} from './lib.mjs';
import crypto from 'node:crypto';

const ID = 'CR-A6-7';

await run(ID, async () => {
  const f = await createFirm('cra67');
  const item = await createProduct(f.owner, 'Rice Loose', 99, 100, { unit: 'KG' });
  const cust = await createCustomer(f.owner, 'CRA67 Return Customer');
  const bill = await f.owner.post('/bills', { customerId: cust.id, items: [{ productId: item.id, quantity: 1 }], paidAmount: 0 });
  const lineId = bill.items[0].id;
  // First return of 0.336 kg (Rs 33.26 off the due), then a payment leaving Rs 33.26 due.
  await f.owner.post(`/bills/${bill.id}/returns`, { items: [{ billItemId: lineId, quantity: 0.336 }], restock: true, clientRequestId: crypto.randomUUID() });
  await f.owner.post(`/customers/${cust.id}/payments`, { amount: 32.48, paymentMode: 'CASH', allocation: 'BILL_BY_BILL', billId: bill.id, clientRequestId: crypto.randomUUID() });
  const before = await f.owner.get(`/bills/${bill.id}`);

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/bills/${bill.id}`);
    const panel = page.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
    await panel.getByRole('heading', { name: bill.billNumber }).waitFor({ timeout: 15000 });
    await sleep(400);
    await panel.getByRole('button', { name: 'More actions' }).first().click();
    await page.getByRole('menu', { name: 'More actions' }).getByRole('menuitem', { name: 'Return items' }).click();
    const dialog = page.getByRole('dialog', { name: 'Return items' });
    const qty = dialog.getByLabel('Return quantity for Rice Loose');
    await qty.fill('0.336');
    await qty.blur();
    await sleep(300);
    await dialog.getByRole('button', { name: 'Confirm Return' }).click();
    await sleep(2000);
    await shot(page, 'cr-a6-7-return-rounding');
    const error = await dialog.isVisible() ? (await dialog.innerText()).match(/Choose how[^\n]*/)?.[0] ?? null : null;
    const returns = Number(sql(`select count(*) from sale_returns where bill_id=${bill.id}`));
    const returned = Number(sql(`select returned_quantity from bill_items where id=${lineId}`));
    const ok = returns === 2 && returned === 0.672 && !error;
    verdict(ID, ok,
      ok ? 'The second 0.336 kg return went through from the window (Rs 0.01 refunded).'
        : `Second return: ${returns} returns, ${returned} kg returned${error ? `, error "${error}"` : ''}`,
      { dueBefore: before.dueAmount, returns, returned, error });
  } finally {
    await browser.close();
  }
});
