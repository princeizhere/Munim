// R2-4: Quick Adjust shows an absolute count but sends a difference computed from the stock
// the page loaded (InventoryPage.tsx:335, `adjustValue - adjustCurrent`), and the server adds
// that difference to the current stock (InventoryService.adjustStock). A sale made after the
// page loaded makes the saved count wrong.
//
// Scenario: Rice has 10 units; /inventory is open and shows 10. Another cashier sells 3
// (a real bill through the API) -> stock is 7. On the still-open page: Quick Adjust Rice,
// type 8 (the counted stock), Save.
//
// Correct behaviour asserted: the stock ends at 8 (the count entered), or the stale adjust
// is refused (stock left at 7 with an error shown). Not: some other number.
import {
  WEB, createFirm, createProduct, createCustomer, launch, newContext, signIn, shot, verdict, run, sleep,
} from '../lib.mjs';

const ID = 'R2-4';

await run(ID, async () => {
  const f = await createFirm('r24');
  const rice = await createProduct(f.owner, 'Rice 1kg R24', 10, 10);
  const cust = await createCustomer(f.owner, 'Cashier Two Buyer R24');

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/inventory');
    const adjustBtn = page.getByRole('button', { name: `Quick adjust ${rice.name}` });
    await adjustBtn.waitFor({ timeout: 20000 });
    await sleep(500);

    // Another cashier sells 3 after the page loaded.
    const bill = await f.owner.post('/bills', { customerId: cust.id, items: [{ productId: rice.id, quantity: 3 }], paidAmount: 0 });
    const stockAfterSale = (await f.owner.get(`/products/${rice.id}`)).stockQuantity;

    // Quick Adjust on the open page: the counted stock is 8.
    await adjustBtn.click();
    const dialog = page.getByRole('dialog');
    await dialog.getByRole('heading', { name: 'Quick Adjust' }).waitFor();
    const shownCurrent = (await dialog.getByText(/Current stock:|In .*:/).first().textContent())?.trim();
    const prefilled = await dialog.getByLabel('Counted stock').inputValue();
    await dialog.getByLabel('Counted stock').fill('8');

    let posted = null;
    page.on('request', (r) => {
      if (r.method() === 'POST' && /\/api\/v1\/inventory\/adjust$/.test(new URL(r.url()).pathname)) posted = r.postDataJSON();
    });
    const respP = page.waitForResponse((r) => r.request().method() === 'POST' && /\/api\/v1\/inventory\/adjust$/.test(new URL(r.url()).pathname), { timeout: 15000 });
    await dialog.getByRole('button', { name: 'Save', exact: true }).click();
    const resp = await respP;
    await sleep(1200);
    await shot(page, 'r2-4-quick-adjust-stale');

    const final = (await f.owner.get(`/products/${rice.id}`)).stockQuantity;
    const history = await f.owner.get(`/inventory/history/${rice.id}`).catch(() => null);
    const adjustRow = Array.isArray(history) ? history.find((h) => h.changeType === 'ADJUSTMENT') : null;

    const refused = resp.status() >= 400 && final === stockAfterSale;
    const correct = final === 8 || refused;
    verdict(ID, correct,
      correct
        ? (final === 8 ? `Stock ended at 8, the count entered (after a sale of 3 made after the page loaded).` : `The stale adjust was refused (${resp.status()}); stock stayed ${final}.`)
        : `The page loaded with 10; a sale of 3 (bill ${bill.billNumber}) made it ${stockAfterSale}. Quick Adjust still showed "${shownCurrent}" (prefilled ${prefilled}); entering 8 sent quantityChange ${posted?.quantityChange} (8 - 10 cached), server answered ${resp.status()}, and stock is now ${final}. Expected 8 (or the stale adjust refused).`,
      {
        stockAtPageLoad: 10, saleAfterLoad: 3, stockAfterSale, dialogShowed: shownCurrent, prefilled,
        entered: 8, postedBody: posted, adjustResponseStatus: resp.status(), finalStock: final, expected: 8,
        adjustHistoryRow: adjustRow ? { quantityChange: adjustRow.quantityChange, stockBefore: adjustRow.stockBefore, stockAfter: adjustRow.stockAfter } : null,
      });
  } finally {
    await browser.close();
  }
});
