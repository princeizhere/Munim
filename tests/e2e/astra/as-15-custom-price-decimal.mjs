// AS-15: typing a decimal price into a custom (not-in-catalog) bill line drops the decimal
// point: "12", ".", "5" becomes Rs 125 instead of Rs 12.50 (BillingPage.tsx:980-984).
//
// A custom line no longer comes from voice (owner, 30 Oct 2026: a spoken item that matches no
// product adds nothing). It comes back when a bill that has one is edited: the Owner bills
// "Dhaniya patta" (not in the catalog) at Rs 10 through the API, then opens it from the Bills
// page's panel with Edit, which loads it into Billing as "Update Bill" with its price box.
//
// Correct behaviour asserted: after typing 1, 2, ., 5 key by key, the price box reads 12.5
// and the line total is Rs. 12.50.
import { WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep, until } from '../lib.mjs';

const ID = 'AS-15';

await run(ID, async () => {
  const f = await createFirm('as15');
  await createProduct(f.owner, 'Parle-G 100g', 10, 200);
  const seeded = await f.owner.post('/bills', {
    items: [{ customName: 'Dhaniya patta', quantity: 1, unitPrice: 10 }], paidAmount: 10, paymentMode: 'CASH',
  });

  const browser = await launch();
  try {
    const page = await (await newContext(browser)).newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/bills?bill=${seeded.id}`);
    const panel = page.getByRole('dialog', { name: `Bill ${seeded.billNumber}` });
    await panel.getByRole('button', { name: 'Edit', exact: true }).click();
    await page.waitForURL((u) => u.pathname === '/billing', { timeout: 15000 });
    // Update Bill sits in the Payment sheet since 11 Nov 2026; the edit's line shows it's loaded.
    const priceBox = page.getByLabel('Price for Dhaniya patta');
    await until(async () => (await priceBox.count()) > 0, 10000, 'custom line');
    await sleep(500);

    const afterEachKey = [];
    await priceBox.click();
    for (const key of ['1', '2', '.', '5']) {
      await page.keyboard.type(key);
      await sleep(150);
      afterEachKey.push({ typed: key, boxShows: await priceBox.inputValue() });
    }
    const finalValue = await priceBox.inputValue();
    // The line's total sits at the right of its row.
    const lineTotal = (await priceBox.locator('xpath=ancestor::div[contains(@class,"items-start")][1]').locator('span.w-20').innerText()).trim();
    // Grand Total is in the Payment sheet since 11 Nov 2026; the bar under the items shows the total.
    const grandTotal = (await page.getByTestId('bill-grand-total').innerText()).trim();
    await shot(page, 'as-15-custom-price-decimal');

    const correct = Number(finalValue) === 12.5 && lineTotal === 'Rs. 12.50';
    verdict(ID, correct,
      correct
        ? 'Typing 1, 2, ., 5 into the custom line price (a bill with a custom item, opened with Edit) gave 12.5 (Rs. 12.50).'
        : `Typing 1, 2, ., 5 into the custom line's price gave "${finalValue}" (line ${lineTotal}, grand total ${grandTotal}); expected 12.5 / Rs. 12.50. The "." vanished right after it was typed.`,
      { seededBill: seeded.billNumber, afterEachKey, finalValue, lineTotal, grandTotal, expected: { value: '12.5', lineTotal: 'Rs. 12.50' } });
  } finally {
    await browser.close();
  }
});
