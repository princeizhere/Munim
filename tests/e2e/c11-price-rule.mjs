// C11: the price rule, and the Manager's rights (27 Oct 2026).
//
// "Only owner and manager can change the price of the item, whether in the catalog page or while
// creating the bill." The same day the owner gave the Manager the Owner's rights except the
// settings, Staff included (for the firms they manage).
// Correct behaviour asserted:
// - (a) A Cashier says an item that isn't in the catalogue (voice, mocked socket): it adds nothing
//   to the bill (owner, 30 Oct 2026: a spoken item that matches no product never becomes a line),
//   the voice panel says '"loose jaggery" — not found', there's no line or price box for it, and
//   Save Bill stays off. Through the API the same bill gets 403 with the message "Only the Owner or
//   a Manager can bill an item that isn't in the catalogue. Add it to the catalogue first.", and
//   nothing is billed.
// - (b) The Manager edits a product's price on the Products page (the normal Edit), and its
//   History panel says "Last changed by <manager>" with "Selling price: Rs 430 → Rs 450".
// - (c) The Manager double-clicks a bill line's price on Billing and bills it at Rs 400 for that
//   bill; the catalogue keeps Rs 450.
// - (d) The Manager's menu has Staff (Dashboard, Reports and My firms are gone). Staff lists the
//   Cashier (with Manage access) and not the owner.
import crypto from 'node:crypto';
import {
  Api, createCustomer, createFirm, createProduct, launch, mockVoice, newContext, run, rand, shot, signIn, sleep, until,
  verdict, WEB,
  openPayment,
} from './lib.mjs';

const ID = 'C11';
const NOT_IN_CATALOGUE = "Only the Owner or a Manager can bill an item that isn't in the catalogue. Add it to the catalogue first.";

/** A spoken item the catalogue doesn't have, as CommandParserService returns it. */
function unmatched(name, { quantity = 2, price = 45 } = {}) {
  return {
    action: 'ADD', productName: name, productId: null, matchedName: null, quantity, price,
    originalText: name, matched: false, message: `ADD ${quantity} x ${name}`,
  };
}

/** Someone the owner adds to the firm with `role`, signed in through the API. */
async function person(f, role, r) {
  const email = `${role.toLowerCase()}-c11-${r}@verify.test`;
  const password = 'Pw-' + crypto.randomBytes(5).toString('hex');
  const name = `${role === 'MANAGER' ? 'Meena' : 'Imran'} ${r}`;
  const made = await f.owner.post('/people', { name, email, password, firms: [{ shopId: f.shopId, role }] });
  const api = new Api(f.shopId);
  await api.login(email, password);
  return { id: made.id, name, email, password, api };
}

await run(ID, async () => {
  const f = await createFirm('c11');
  const r = rand();
  const ownerName = 'Owner c11';
  const productName = `Atta ${r}`;
  const product = await createProduct(f.owner, productName, 430, 50);
  const buyer = await createCustomer(f.owner, `Premium Traders ${r}`);
  const manager = await person(f, 'MANAGER', r);
  const cashier = await person(f, 'CASHIER', r);

  // (a) Through the API: the Cashier's bill with an item not in the catalogue is refused, nothing billed.
  const billsBefore = (await f.owner.get('/bills?size=100')).totalElements;
  let apiStatus = null;
  let apiMessage = null;
  try {
    await cashier.api.post('/bills', {
      customerId: buyer.id, paidAmount: 0, items: [{ customName: 'Loose jaggery', quantity: 2, unitPrice: 45 }],
    }, { okStatuses: [403] });
    apiStatus = 403;
  } catch (err) {
    apiStatus = err.message;
  }
  try {
    await cashier.api.post('/bills', { items: [{ customName: 'Loose jaggery', quantity: 2, unitPrice: 45 }] });
  } catch (err) {
    apiMessage = /"error":"([^"]*)"/.exec(err.message)?.[1] ?? err.message;
  }
  const billsAfter = (await f.owner.get('/bills?size=100')).totalElements;
  const apiOk = apiStatus === 403 && apiMessage === NOT_IN_CATALOGUE && billsAfter === billsBefore;

  const browser = await launch({ voice: true });
  try {
    // ── (a) The Cashier says an item that isn't in the catalogue ──
    const cp = await (await newContext(browser)).newPage();
    const voice = await mockVoice(cp);
    await signIn(cp, cashier.email, cashier.password);
    await cp.goto(`${WEB}/billing`);
    await cp.getByRole('button', { name: 'Voice billing' }).click();
    await until(() => voice.sockets.length >= 1, 10000, 'voice socket');
    await cp.getByRole('button', { name: 'Stop Listening' }).waitFor();
    voice.send(voice.sockets[0], { type: 'result', text: 'do kilo loose jaggery 45 wala', products: [unmatched('loose jaggery')] });
    const notFound = await cp.getByText('"loose jaggery" — not found').first().waitFor({ timeout: 15000 })
      .then(() => true, () => false);
    await sleep(500);
    await shot(cp, 'c11-cashier-custom-item');
    await cp.getByRole('button', { name: 'Stop Listening' }).click();
    await cp.locator('h3:has-text("Voice Command") + button').click();
    await sleep(300);
    const cashierLines = await cp.getByLabel('Quantity for loose jaggery').count();
    const cashierBoxes = await cp.getByLabel('Price for loose jaggery').count();
    const cartEmpty = await cp.getByText('Add products to start billing').count() > 0;
    // Save Bill is in the Payment sheet since 11 Nov 2026: with an empty cart, Payment stays off.
    const cashierSaveOn = await cp.getByTestId('billing-payment').isEnabled();
    const cashierOk = notFound && cashierLines === 0 && cashierBoxes === 0 && cartEmpty && !cashierSaveOn;

    // ── (b) The Manager changes the product's price on Products ──
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, manager.email, manager.password);
    await page.locator('nav a').first().waitFor({ timeout: 15000 });
    const navText = await page.locator('nav').innerText();
    await page.goto(`${WEB}/products`);
    await page.getByRole('button', { name: `Edit ${productName}` }).click();
    const priceBox = page.locator('label:has-text("Selling Price") + input');
    await priceBox.fill('450');
    const [put] = await Promise.all([
      page.waitForResponse((res) => res.url().includes(`/api/v1/products/${product.id}`) && res.request().method() === 'PUT'),
      page.getByRole('button', { name: 'Update Product' }).click(),
    ]);
    await page.getByRole('button', { name: `History of ${productName}` }).click();
    await page.getByText('Changes', { exact: true }).waitFor({ timeout: 15000 });
    await sleep(300);
    const historyText = await page.locator('.fixed.inset-0').last().innerText();
    await shot(page, 'c11-manager-product-history');
    const productOk = put.status() === 200 && historyText.includes(`Last changed by ${manager.name}`)
      && /Selling price:\s*Rs 430\s*→\s*Rs 450/.test(historyText);

    // ── (c) The Manager's price for one bill ──
    await page.goto(`${WEB}/billing`);
    await page.getByText(productName).first().click();
    const priceText = page.getByTitle('Double-click to change the price for this bill');
    await priceText.waitFor({ timeout: 15000 });
    await priceText.dblclick();
    const lineBox = page.getByLabel(`Price for ${productName}`);
    await lineBox.fill('400');
    await lineBox.press('Enter');
    await sleep(300);
    await openPayment(page);
    const [post] = await Promise.all([
      page.waitForResponse((res) => res.url().includes('/api/v1/bills') && res.request().method() === 'POST'),
      page.getByRole('button', { name: 'Save Bill' }).click(),
    ]);
    const saved = await post.json();
    const bill = await f.owner.get(`/bills/${saved.id}`);
    const line = bill.items.find((i) => i.productId === product.id);
    const catalogue = await f.owner.get(`/products/${product.id}`);
    await shot(page, 'c11-manager-bill-price');
    const billOk = post.status() === 201 && Number(line?.unitPrice) === 400 && Number(catalogue.sellingPrice) === 450;

    // ── (d) The Manager's menu and Staff ──
    await page.goto(`${WEB}/staff`);
    await page.getByRole('heading', { name: 'Staff' }).waitFor({ timeout: 15000 });
    await page.getByText(cashier.name).first().waitFor({ timeout: 15000 });
    const staffText = await page.locator('body').innerText();
    const cashierRow = page.locator('div', { hasText: cashier.name })
      .filter({ has: page.getByRole('button', { name: 'Manage access' }) }).last();
    const canManageCashier = await cashierRow.getByRole('button', { name: 'Manage access' }).count() > 0;
    await shot(page, 'c11-manager-staff');
    const menuOk = /\bStaff\b/.test(navText) && !/Dashboard|Reports|My firms/.test(navText);
    const staffOk = staffText.includes(cashier.name) && staffText.includes(`${manager.name} (you)`)
      && !staffText.includes(ownerName) && canManageCashier;

    const details = {
      apiStatus, apiMessage, billsBefore, billsAfter, apiOk,
      notFound, cashierLines, cashierBoxes, cartEmpty, cashierSaveOn, cashierOk,
      productPut: put.status(), productOk, historyText,
      billStatus: post.status(), billedAt: line?.unitPrice, catalogueAfter: catalogue.sellingPrice, billOk,
      navText, menuOk, canManageCashier, staffOk,
    };
    const correct = apiOk && cashierOk && productOk && billOk && menuOk && staffOk;
    verdict(ID, correct,
      correct
        ? 'A Cashier\'s spoken item that isn\'t in the catalogue added nothing ("not found" in the voice panel, no line or price box, Save off; 403 with the message through the API). The Manager changed a product\'s price on Products (History shows it), billed a line at Rs 400 for one bill, and has Staff but no Dashboard, Reports or My firms.'
        : 'The price rule or the Manager\'s rights did not behave as expected.',
      details);
  } finally {
    await browser.close();
  }
});
