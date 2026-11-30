// CR-G4-3 (third Codex review of the fixes, 4 Nov 2026): the Return items window turned amounts into
// millionths with toFixed(6), which on large ones is off (8999999999.55 → 8999999999.549999). A
// Rs 9,000,000,000 bill with Rs 0.45 off has rate 0.99999999995, 1.0000000000 at 10 places on the
// server but 0.9999999999 in the window: half of a Rs 99,999,999.99 line came to Rs 49,999,999.99
// there and Rs 50,000,000.00 on the server. With Rs 49,999,999.99 due the window sent no refund
// mode, and the server said "Choose how the refund is paid".
//
// Correct behaviour asserted: that half-line return goes through from the window (Rs 0.01 refunded).
import {
  WEB, createFirm, createProduct, createCustomer, launch, newContext, signIn, shot, verdict, run, sleep, sql, pool,
} from './lib.mjs';
import crypto from 'node:crypto';

const ID = 'CR-G4-3';

await run(ID, async () => {
  const f = await createFirm('crg43');
  const big = await createProduct(f.owner, 'Gold Bar Loose', 99999999.99, 1000, { unit: 'KG' });
  // A line can be Rs 99,999,999.99 at most: 89 more such lines.
  const bars = await pool([...Array(89).keys()], 8, (i) => createProduct(f.owner, `Silver Bar ${i + 1}`, 99999999.99, 1000));
  const small = await createProduct(f.owner, 'Paper Bag', 0.9, 1000);
  const cust = await createCustomer(f.owner, 'CRG43 Return Customer');
  // Subtotal 90 × 99,999,999.99 + 0.90 = 9,000,000,000.00; Rs 0.45 off; Rs 49,999,999.99 left due.
  const bill = await f.owner.post('/bills', {
    customerId: cust.id,
    items: [{ productId: big.id, quantity: 1 }, ...bars.map((b) => ({ productId: b.id, quantity: 1 })), { productId: small.id, quantity: 1 }],
    discountAmount: 0.45, discountType: 'FLAT', paidAmount: 50000000.45, paymentMode: 'CASH',
  });
  // A payment can be Rs 99,999,999.99 at most: 89 more such payments leave Rs 49,999,999.99 due.
  for (let i = 0; i < 89; i++) {
    await f.owner.post(`/customers/${cust.id}/payments`, { amount: 99999999.99, paymentMode: 'CASH', allocation: 'BILL_BY_BILL', billId: bill.id, clientRequestId: crypto.randomUUID() });
  }
  const before = await f.owner.get(`/bills/${bill.id}`);
  if (Number(bill.subtotal) !== 9000000000 || Number(bill.totalAmount) !== 8999999999.55 || Number(before.dueAmount) !== 49999999.99) {
    throw new Error(`bill subtotal ${bill.subtotal}, total ${bill.totalAmount}, due ${before.dueAmount}`);
  }
  const lineId = bill.items.find((i) => i.productId === big.id).id;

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
    const qty = dialog.getByLabel(`Return quantity for ${big.name}`);
    await qty.fill('0.5');
    await qty.blur();
    await sleep(300);
    await dialog.getByRole('button', { name: 'Confirm Return' }).click();
    await sleep(2000);
    await shot(page, 'cr-g4-3-return-large-amount');
    const error = await dialog.isVisible() ? (await dialog.innerText()).match(/Choose how[^\n]*/)?.[0] ?? null : null;
    const returns = Number(sql(`select count(*) from sale_returns where bill_id=${bill.id}`));
    const returned = Number(sql(`select returned_quantity from bill_items where id=${lineId}`));
    const ok = returns === 1 && returned === 0.5 && !error;
    verdict(ID, ok,
      ok ? 'Half of the Rs 99,999,999.99 line came back from the window (Rs 50,000,000.00, Rs 0.01 refunded).'
        : `Half-line return: ${returns} returns, ${returned} kg returned${error ? `, error "${error}"` : ''}`,
      { due: before.dueAmount, returns, returned, error });
  } finally {
    await browser.close();
  }
});
