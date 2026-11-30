// B5-4: editing a credit (unpaid) bill and saving without touching the payment section
// records a full CASH payment for the new total.
//
// Correct behaviour asserted: after the edit the bill still has no payments and its due is
// the new total (Rs 5,200); the customer's due goes 5,000 -> 5,200.
import {
  WEB, createFirm, createProduct, createCustomer, launch, newContext, signIn, shot, verdict, run, sleep,
  openPayment,
} from './lib.mjs';

const ID = 'B5-4';

await run(ID, async () => {
  const f = await createFirm('b54');
  const rice = await createProduct(f.owner, 'Rice Bag 25kg', 1000, 100);
  const sugar = await createProduct(f.owner, 'Sugar 1kg', 200, 100);
  const cust = await createCustomer(f.owner, 'Credit Customer B54');
  // Rs 5,000 credit bill: nothing paid, all due.
  const bill = await f.owner.post('/bills', { customerId: cust.id, items: [{ productId: rice.id, quantity: 5 }], paidAmount: 0 });
  const before = await f.owner.get(`/bills/${bill.id}`);
  const custBefore = await f.owner.get(`/customers/${cust.id}`);

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    // The bill's panel on the Bills page (there's no bill page since 29 Oct 2026), then its Edit.
    await page.goto(`${WEB}/bills?bill=${bill.id}`);
    await page.getByRole('dialog', { name: `Bill ${bill.billNumber}` }).getByRole('button', { name: 'Edit', exact: true }).click();
    // Update Bill sits in the Payment sheet since 11 Nov 2026; the edit's line shows it's loaded.
    await page.getByLabel('Quantity for Rice Bag 25kg').waitFor();
    // Edit: add one Sugar 1kg (Rs 200) -> new total Rs 5,200. Payment section untouched.
    await page.getByRole('button', { name: /Sugar 1kg/ }).click();
    await page.getByLabel('Quantity for Sugar 1kg').waitFor();
    await sleep(300);
    // What the payment panel shows before saving (the Payment sheet, opened from the bar).
    await openPayment(page);
    const methodPressed = await page.locator('button[aria-pressed="true"]').allInnerTexts().catch(() => []);
    const collectNow = await page.getByLabel('Amount received').getAttribute('placeholder').catch(() => null);
    await shot(page, 'b5-4-edit-credit-bill-before-save');
    const [resp] = await Promise.all([
      page.waitForResponse((r) => r.url().includes(`/api/v1/bills/${bill.id}`) && r.request().method() === 'PUT'),
      page.getByRole('button', { name: 'Update Bill' }).click(),
    ]);
    const putBody = resp.request().postDataJSON();
    await sleep(800);
    await shot(page, 'b5-4-edit-credit-bill-after-save');

    const after = await f.owner.get(`/bills/${bill.id}`);
    const custAfter = await f.owner.get(`/customers/${cust.id}`);
    const payments = (after.payments ?? []).map((p) => ({ amount: p.amount, mode: p.paymentMode }));
    const details = {
      before: { total: before.totalAmount, paid: before.paidAmount, due: before.dueAmount, payments: before.payments?.length ?? 0, customerDue: custBefore.totalDue },
      uiBeforeSave: { activeToggles: methodPressed, collectNowPlaceholder: collectNow },
      putRequestBody: { paidAmount: putBody.paidAmount, paymentMode: putBody.paymentMode },
      after: { total: after.totalAmount, paid: after.paidAmount, due: after.dueAmount, payments, customerDue: custAfter.totalDue },
    };
    const correct = Number(after.totalAmount) === 5200 && Number(after.dueAmount) === 5200 && payments.length === 0;
    verdict(ID, correct,
      correct
        ? 'Edit kept the bill unpaid: due Rs 5,200, no payment recorded.'
        : `Edited credit bill to Rs ${after.totalAmount} without touching payment: PUT sent paidAmount=${putBody.paidAmount} ${putBody.paymentMode}; bill now paid ${after.paidAmount}, due ${after.dueAmount}, payments ${JSON.stringify(payments)}; customer due ${custBefore.totalDue} -> ${custAfter.totalDue}.`,
      details);
  } finally {
    await browser.close();
  }
});
