// CR-A5a-2: editing a bill with a stored discount left the discount out of the edit's total, so a
// paid walk-in bill (Rs 100 of goods, Rs 10 off, Rs 90 paid) showed Rs 10 more to collect: Update
// was blocked until Rs 10 was entered, which the server then refused as an overpayment.
//
// Correct behaviour asserted: the edit shows a Rs 90 total and nothing due, and Update saves.
import {
  WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep,
  openPayment,
} from './lib.mjs';

const ID = 'CR-A5a-2';

await run(ID, async () => {
  const f = await createFirm('cra5a2');
  const oil = await createProduct(f.owner, 'Mustard Oil 1L', 100, 100);
  // Walk-in bill: Rs 100 of goods, Rs 10 discount, Rs 90 paid in cash.
  const bill = await f.owner.post('/bills', {
    items: [{ productId: oil.id, quantity: 1 }], discountAmount: 10, discountType: 'FLAT', paidAmount: 90, paymentMode: 'CASH',
  });
  const before = await f.owner.get(`/bills/${bill.id}`);

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/bills?bill=${bill.id}`);
    await page.getByRole('dialog', { name: `Bill ${bill.billNumber}` }).getByRole('button', { name: 'Edit', exact: true }).click();
    const update = page.getByRole('button', { name: 'Update Bill' });
    await page.getByLabel('Quantity for Mustard Oil 1L').waitFor();
    await sleep(800);
    // Update Bill sits in the Payment sheet since 11 Nov 2026.
    await openPayment(page);
    const enabled = await update.isEnabled();
    const panelText = (await page.locator('body').innerText()).match(/Grand Total[\s\S]{0,80}/)?.[0]?.replace(/\s+/g, ' ') ?? '';
    await shot(page, 'cr-a5a-2-edit-bill-discount');
    let status = null;
    let after = null;
    if (enabled) {
      const [resp] = await Promise.all([
        page.waitForResponse((r) => r.url().includes(`/api/v1/bills/${bill.id}`) && r.request().method() === 'PUT'),
        update.click(),
      ]);
      status = resp.status();
      await sleep(500);
      after = await f.owner.get(`/bills/${bill.id}`);
    }
    const correct = enabled && status === 200 && Number(after?.totalAmount) === 90 && Number(after?.dueAmount) === 0;
    verdict(ID, correct,
      correct
        ? 'Edit of the discounted paid bill saved: total Rs 90, nothing due.'
        : `Edit of a Rs 90 (Rs 100 - Rs 10 off) fully paid walk-in bill: Update ${enabled ? `sent, status ${status}` : 'blocked'}; panel "${panelText}".`,
      { before: { subtotal: before.subtotal, discount: before.discountAmount, total: before.totalAmount, paid: before.paidAmount },
        updateEnabled: enabled, putStatus: status, panelText,
        after: after && { total: after.totalAmount, paid: after.paidAmount, due: after.dueAmount } });
  } finally {
    await browser.close();
  }
});
