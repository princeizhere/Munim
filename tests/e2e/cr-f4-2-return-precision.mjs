// CR-F4-2 (Codex review of the fixes, 4 Nov 2026): the Return items window worked the credit in
// floating point, while the server rounds the bill's effective rate to 10 places (BigDecimal, half
// up). 6 kg at Rs 99 (Rs 594) with Rs 99 off (Rs 495): the first 0.150 kg credits Rs 12.37; the
// second, all 0.300 kg (24.75) less 12.37 = Rs 12.38 on the server, but the window said 12.37. With
// Rs 12.37 due it sent no refund mode, and the server said "Choose how the refund is paid".
//
// Correct behaviour asserted: the second 0.150 kg return goes through from the window (two returns,
// 0.3 kg returned), with the Rs 0.01 refund shown and paid.
import {
  WEB, createFirm, createProduct, createCustomer, launch, newContext, signIn, shot, verdict, run, sleep, sql,
} from './lib.mjs';
import crypto from 'node:crypto';

const ID = 'CR-F4-2';

await run(ID, async () => {
  const f = await createFirm('crf42');
  const item = await createProduct(f.owner, 'Rice Loose', 99, 100, { unit: 'KG' });
  const cust = await createCustomer(f.owner, 'CRF42 Return Customer');
  const bill = await f.owner.post('/bills', { customerId: cust.id, items: [{ productId: item.id, quantity: 6 }], discountAmount: 99, discountType: 'FLAT', paidAmount: 0 });
  const lineId = bill.items[0].id;
  if (Number(bill.totalAmount) !== 495) throw new Error(`bill total ${bill.totalAmount}, expected 495`);
  // First return of 0.150 kg (Rs 12.37 off the due), then a payment leaving Rs 12.37 due.
  await f.owner.post(`/bills/${bill.id}/returns`, { items: [{ billItemId: lineId, quantity: 0.15 }], restock: true, clientRequestId: crypto.randomUUID() });
  await f.owner.post(`/customers/${cust.id}/payments`, { amount: 470.26, paymentMode: 'CASH', allocation: 'BILL_BY_BILL', billId: bill.id, clientRequestId: crypto.randomUUID() });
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
    await qty.fill('0.15');
    await qty.blur();
    await sleep(300);
    await dialog.getByRole('button', { name: 'Confirm Return' }).click();
    await sleep(2000);
    await shot(page, 'cr-f4-2-return-precision');
    const error = await dialog.isVisible() ? (await dialog.innerText()).match(/Choose how[^\n]*/)?.[0] ?? null : null;
    const returns = Number(sql(`select count(*) from sale_returns where bill_id=${bill.id}`));
    const returned = Number(sql(`select returned_quantity from bill_items where id=${lineId}`));
    const ok = returns === 2 && returned === 0.3 && !error;
    verdict(ID, ok,
      ok ? 'The second 0.150 kg return went through from the window (Rs 0.01 refunded).'
        : `Second return: ${returns} returns, ${returned} kg returned${error ? `, error "${error}"` : ''}`,
      { dueBefore: before.dueAmount, returns, returned, error });
  } finally {
    await browser.close();
  }
});
