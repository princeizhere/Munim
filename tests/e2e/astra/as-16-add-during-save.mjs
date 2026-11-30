// AS-16: a product added while Save Bill is waiting for the server is wiped when the save
// succeeds. handleSaveBill sends the cart as it was at the click, the product cards stay
// clickable while saving, and success calls resetBill() which clears the whole cart
// (BillingPage.tsx:683-723).
//
// Scenario: Parle-G x1 -> Save Bill (POST /bills held for 3 s with page.route) -> tap the
// Maggi card while it's pending -> the save returns.
//
// Correct behaviour asserted: either the tap is refused while saving (the cart never shows
// Maggi), or Maggi is still in the cart after the save.
import { createFirm, createProduct, launch, shot, verdict, run, sleep, until, openPayment } from '../lib.mjs';
import { openBilling, cartLines } from './common.mjs';

const ID = 'AS-16';
const HOLD_MS = 3000;

await run(ID, async () => {
  const f = await createFirm('as16');
  await createProduct(f.owner, 'Parle-G 100g', 10, 200);
  await createProduct(f.owner, 'Maggi 70g', 14, 200);

  const browser = await launch();
  try {
    const { page } = await openBilling(browser, f, { waitFor: /Parle-G 100g/ });
    let posted = null;
    await page.route(/\/api\/v1\/bills$/, async (route) => {
      if (route.request().method() !== 'POST') return route.continue();
      posted = route.request().postDataJSON();
      await sleep(HOLD_MS); // a slow answer
      await route.continue();
    });

    await page.getByRole('button', { name: /Parle-G 100g/ }).click();
    await until(async () => (await cartLines(page)).length === 1, 5000, 'Parle-G line');
    await openPayment(page); // Save Bill is in the Payment sheet since 11 Nov 2026
    const save = page.getByRole('button', { name: /Save Bill/ });
    const respP = page.waitForResponse((r) => r.request().method() === 'POST' && /\/api\/v1\/bills$/.test(new URL(r.url()).pathname), { timeout: 15000 });
    await save.click();
    await page.getByRole('button', { name: /Saving/ }).waitFor({ timeout: 3000 });
    await sleep(300);
    // While the save is pending: tap Maggi.
    await page.getByRole('button', { name: /Maggi 70g/ }).click({ timeout: 2000 }).catch((e) => e);
    await sleep(300);
    const cartDuringSave = await cartLines(page);
    const resp = await respP;
    const saved = await resp.json();
    await sleep(1000);
    const cartAfterSave = await cartLines(page);
    await shot(page, 'as-16-add-during-save');

    const maggiShownDuringSave = cartDuringSave.some((l) => l.name === 'Maggi 70g');
    const maggiKept = cartAfterSave.some((l) => l.name === 'Maggi 70g');
    const correct = !maggiShownDuringSave || maggiKept;
    verdict(ID, correct,
      correct
        ? (maggiShownDuringSave ? 'Maggi, added during the save, is still in the cart afterwards.' : 'The cart refused changes while saving.')
        : `While Save was pending (${HOLD_MS} ms) the Maggi tap was accepted (cart: ${cartDuringSave.map((l) => `${l.name} x${l.qty}`).join(', ')}); the server saved ${saved.billNumber} with ${saved.items.map((i) => `${i.productName} x${i.quantity}`).join(', ')} only, and after success the cart was emptied: Maggi was lost. Expected Maggi to stay in the cart (or the tap to be refused).`,
      {
        postedItems: posted?.items, savedBill: { billNumber: saved.billNumber, items: saved.items.map((i) => ({ name: i.productName, quantity: i.quantity })) },
        cartDuringSave, cartAfterSave,
      });
  } finally {
    await browser.close();
  }
});
