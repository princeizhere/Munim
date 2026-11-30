// CR-A6-4 (Codex review, 4 Nov 2026): Cancel, X and the backdrop of Record Payment worked while the
// payment was being saved. Closing doesn't stop the request, and opening the window again starts a
// new payment with a fresh retry id, so the same receipt saved again was recorded twice.
//
// Correct behaviour asserted: while the save is pending the window can't be closed (Cancel and X
// are disabled, a click on the backdrop leaves it open); it closes once the payment is recorded.
import {
  WEB, createFirm, createProduct, createCustomer, launch, newContext, signIn, shot, verdict, run, sleep,
} from './lib.mjs';

const ID = 'CR-A6-4';

await run(ID, async () => {
  const f = await createFirm('cra64');
  const item = await createProduct(f.owner, 'Mustard Oil 15L', 2500, 100);
  const cust = await createCustomer(f.owner, 'CRA64 Close Customer');
  await f.owner.post('/bills', { customerId: cust.id, items: [{ productId: item.id, quantity: 4 }], paidAmount: 0 });

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    const path = `/api/v1/customers/${cust.id}/payments`;
    let release;
    const released = new Promise((r) => { release = r; });
    await page.route((url) => new URL(url).pathname === path, async (route) => {
      if (route.request().method() !== 'POST') return route.continue();
      await Promise.race([released, sleep(15000)]);
      await route.continue();
    });
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/customers');
    const row = page.getByText('CRA64 Close Customer', { exact: true }).locator('xpath=..');
    await row.getByRole('button', { name: 'Record Payment' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByPlaceholder('Enter amount').fill('4000');
    await dialog.getByRole('button', { name: 'Record Payment' }).click();
    await sleep(500);
    // The save is pending: try Cancel, then the backdrop.
    await dialog.getByRole('button', { name: 'Cancel' }).click({ force: true, timeout: 3000 }).catch(() => {});
    await sleep(300);
    const afterCancel = await dialog.isVisible();
    await page.mouse.click(5, 5);
    await sleep(300);
    const afterBackdrop = await dialog.isVisible();
    await shot(page, 'cr-a6-4-payment-close-while-saving');
    release();
    await sleep(2000);
    const closedAfterSave = !(await dialog.isVisible());
    const ok = afterCancel && afterBackdrop && closedAfterSave;
    verdict(ID, ok,
      ok ? 'The window stayed open while the payment was saving, and closed once it was recorded.'
        : `While saving: open after Cancel ${afterCancel}, after a backdrop click ${afterBackdrop}; closed after the save ${closedAfterSave}`,
      { afterCancel, afterBackdrop, closedAfterSave });
  } finally {
    await browser.close();
  }
});
