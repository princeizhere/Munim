// C5: a price for one bill only (27 Oct 2026).
//
// Correct behaviour asserted:
// - The Owner double-clicks a catalogue line's price and types another (a regular customer's
//   rate); Esc puts the old price back, Enter keeps the new one. The saved bill has that price;
//   the product's catalogue price is unchanged. No price box shows until the double-click.
// - A Cashier sees the line's price; double-clicking it changes nothing.
import crypto from 'node:crypto';
import {
  Api, createCustomer, createFirm, createProduct, launch, newContext, shot, signIn, verdict, run, rand, sleep, WEB,
  openPayment,
} from './lib.mjs';

const ID = 'C5';

await run(ID, async () => {
  const f = await createFirm('c5');
  const r = rand();
  const name = `Atta ${r}`;
  const product = await createProduct(f.owner, name, 430, 50);
  await createCustomer(f.owner, `Premium Traders ${r}`);
  const cashierEmail = `cashier-c5-${r}@verify.test`;
  const cashierPassword = 'Cash-' + crypto.randomBytes(5).toString('hex');
  await f.owner.post('/people', {
    name: `Cashier ${r}`, email: cashierEmail, password: cashierPassword, firms: [{ shopId: f.shopId, role: 'CASHIER' }],
  });
  const cashier = new Api(f.shopId);
  await cashier.login(cashierEmail, cashierPassword);

  const browser = await launch();
  try {
    // ── The Owner: 400 for this bill
    const page = await (await newContext(browser)).newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/billing`);
    await page.getByText(name).first().click();
    const priceText = page.getByTitle('Double-click to change the price for this bill');
    await priceText.waitFor({ timeout: 15000 });
    const boxBefore = await page.getByLabel(`Price for ${name}`).count();
    const priceBox = page.getByLabel(`Price for ${name}`);
    await priceText.dblclick();
    await priceBox.fill('999');
    await priceBox.press('Escape');
    const afterEscape = (await priceText.innerText()).trim();
    await priceText.dblclick();
    await priceBox.fill('400');
    await shot(page, 'c5-owner-editing');
    await priceBox.press('Enter');
    await sleep(300);
    const afterEnter = (await priceText.innerText()).trim();
    await shot(page, 'c5-owner-price');
    await openPayment(page);
    const [resp] = await Promise.all([
      page.waitForResponse((res) => res.url().includes('/api/v1/bills') && res.request().method() === 'POST'),
      page.getByRole('button', { name: 'Save Bill' }).click(),
    ]);
    const saved = await resp.json();
    const bill = await f.owner.get(`/bills/${saved.id}`);
    const line = bill.items.find((i) => i.productId === product.id);
    const after = await f.owner.get(`/products/${product.id}`);
    const ownerOk = boxBefore === 0 && afterEscape === 'Rs. 430.00 / PC' && afterEnter === 'Rs. 400.00 / PC'
      && resp.status() === 201 && Number(line?.unitPrice) === 400 && Number(bill.totalAmount) === 400
      && Number(after.sellingPrice) === 430;

    // ── A Cashier: the price is shown, not editable
    const cp = await (await newContext(browser)).newPage();
    await signIn(cp, cashierEmail, cashierPassword);
    await cp.goto(`${WEB}/billing`);
    await cp.getByText(name).first().click();
    await cp.getByLabel(`Quantity for ${name}`).waitFor({ timeout: 15000 });
    await cp.getByText('Rs. 430.00 / PC').dblclick();
    await sleep(200);
    const cashierBoxes = await cp.getByLabel(`Price for ${name}`).count();
    const cashierLine = (await cp.locator('body').innerText()).includes('Rs. 430.00 / PC');
    await shot(cp, 'c5-cashier-price');
    const cashierOk = cashierBoxes === 0 && cashierLine;

    const details = { boxBefore, afterEscape, afterEnter, status: resp.status(), billedAt: line?.unitPrice, total: bill.totalAmount,
      catalogueAfter: after.sellingPrice, ownerOk, cashierBoxes, cashierLine, cashierOk };
    const correct = ownerOk && cashierOk;
    verdict(ID, correct,
      correct
        ? `The Owner double-clicked the price (Esc kept Rs 430), billed ${name} at Rs 400 for this bill; the catalogue stayed at Rs 430. A Cashier's double-click opened nothing.`
        : 'Changing the price on a bill line did not behave as expected.',
      details);
  } finally {
    await browser.close();
  }
});
