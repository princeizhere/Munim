// R2-16: the catalogue order form and Take Order stay editable while the order is being sent,
// and success clears changes made after the request snapshot.
//   Catalogue: ReviewOrder.send() builds the body before awaiting placeOrder; the quantity
//   steppers, Remove and contact fields aren't disabled while `sending` (CataloguePage.tsx:
//   415-438, 470-545); onPlaced() empties the whole cart (:369-374).
//   Take Order: handleSave() builds the payload, awaits the save, then setDraft(EMPTY_DRAFT)
//   (TakeOrderPage.tsx:303-324); the steppers, Remove and Notes aren't disabled while saving.
//
// Scenario (each half): an order for 2 packets; Send / Save is held 3 s (page.route); while
// it's pending, press + three times (5 packets); then let the request finish.
//
// Correct behaviour asserted (each half): either the change is refused while sending (the
// quantity stays 2), or it isn't lost (the shop gets 5, or the 5 is still there afterwards).
import {
  WEB, hostOrigin, createFirm, createProduct, createCustomer, launch, newContext, signIn, shot, verdict, run, sleep, rand,
} from '../lib.mjs';

const ID = 'R2-16';
// Long enough for three refused clicks (each waits its 1 s timeout once the form is frozen)
// to finish before the held request is let go; an unfrozen form accepts them at once.
const HOLD_MS = 5000;

/** Clicks + up to `times` times; a disabled button counts as refused. */
async function pressPlus(btn, times) {
  let accepted = 0;
  for (let i = 0; i < times; i++) {
    const ok = await btn.click({ timeout: 1000 }).then(() => true, () => false);
    if (ok) accepted++;
    await sleep(100);
  }
  return accepted;
}

async function catalogueHalf(browser, f, product) {
  const page = await (await newContext(browser)).newPage();
  const origin = hostOrigin(f.subdomain);
  await page.goto(origin + '/');
  await page.getByRole('button', { name: `Add ${product.name}` }).click();
  await page.getByRole('button', { name: /Review order/ }).click();
  const dialog = page.getByRole('dialog', { name: 'Review your order' });
  const qtyInput = dialog.getByRole('spinbutton', { name: 'Quantity' });
  const plus = dialog.getByRole('button', { name: 'Increase quantity' });
  await plus.click();
  const qtyAtSend = await qtyInput.inputValue();
  const phone = '9' + String(Math.floor(Math.random() * 1e9)).padStart(9, '0');
  await dialog.getByPlaceholder('e.g. Sharma Kirana Store').fill('R2-16 Buyer');
  await dialog.getByPlaceholder('98765 43210').fill(phone);

  let posted = null;
  await page.route(/\/api\/v1\/public\/catalogue\/[^/]+\/orders$/, async (route) => {
    if (route.request().method() !== 'POST') return route.continue();
    posted = route.request().postDataJSON();
    await sleep(HOLD_MS);
    await route.continue();
  });
  await dialog.getByRole('button', { name: 'Send order' }).click();
  await dialog.getByRole('button', { name: /Sending/ }).waitFor({ timeout: 3000 });
  const plusAccepted = await pressPlus(plus, 3);
  const qtyDuringSending = await qtyInput.inputValue().catch(() => null);
  const contactEditable = await dialog.getByPlaceholder('98765 43210').isEditable().catch(() => null);
  await shot(page, 'r2-16-catalogue-during-sending');
  await page.getByRole('heading', { name: 'Order sent' }).waitFor({ timeout: 15000 });
  await sleep(500);
  const cartAfter = await page.evaluate((k) => localStorage.getItem(k), `munim:catalogue-cart:${f.subdomain}`);
  await shot(page, 'r2-16-catalogue-after');
  await page.context().close();

  const orders = (await f.owner.get(`/orders?status=PENDING&q=${phone}&size=100`)).content;
  const order = orders.find((o) => o.customerPhone === phone);
  const serverQty = order?.items?.[0]?.quantity ?? null;
  const cartLines = cartAfter ? JSON.parse(cartAfter) : [];
  const keptQty = cartLines.find((l) => l.id === product.id)?.qty ?? null;
  const refused = qtyDuringSending === qtyAtSend;
  const correct = refused || serverQty === Number(qtyDuringSending) || keptQty === Number(qtyDuringSending);
  return {
    correct,
    summary: correct
      ? (refused ? 'catalogue refused the change while sending' : 'catalogue kept the change')
      : `Catalogue: sent ${qtyAtSend}; while "Sending…" (${HOLD_MS} ms) + was accepted ${plusAccepted}/3 times and the form showed ${qtyDuringSending}; the shop got order #${order?.id} with ${serverQty}, and after "Order sent" the cart is ${cartAfter} (the ${qtyDuringSending} is gone).`,
    details: { qtyAtSend, postedItems: posted?.items, plusAcceptedWhileSending: plusAccepted, qtyDuringSending, contactEditableWhileSending: contactEditable, orderId: order?.id, serverQty, cartAfterSuccess: cartLines },
  };
}

async function takeOrderHalf(browser, f, product, cust) {
  const page = await (await newContext(browser)).newPage();
  await signIn(page, f.email, f.password);
  await page.goto(WEB + '/take-order');
  await page.getByRole('button', { name: new RegExp(cust.name) }).click();
  await page.getByRole('button', { name: 'Add', exact: true }).first().click();
  await page.getByText('Order summary').first().waitFor();
  const plus = page.getByRole('button', { name: 'Increase quantity' }).first();
  const qtyInput = page.getByRole('spinbutton', { name: 'Quantity' }).first();
  await plus.click();
  const qtyAtSave = await qtyInput.inputValue();

  let posted = null;
  await page.route(/\/api\/v1\/orders$/, async (route) => {
    if (route.request().method() !== 'POST') return route.continue();
    posted = route.request().postDataJSON();
    await sleep(HOLD_MS);
    await route.continue();
  });
  const respP = page.waitForResponse((r) => r.request().method() === 'POST' && /\/api\/v1\/orders$/.test(new URL(r.url()).pathname), { timeout: 15000 });
  const saveBtn = page.locator('button:visible', { hasText: 'Save Order' }).first();
  await saveBtn.click();
  await sleep(300);
  const saveDisabled = await saveBtn.isDisabled();
  const plusAccepted = await pressPlus(plus, 3);
  const qtyDuringSave = await qtyInput.inputValue().catch(() => null);
  const notesEditable = await page.getByPlaceholder('e.g. deliver by Saturday').isEditable().catch(() => null);
  await shot(page, 'r2-16-take-order-during-save');
  const resp = await respP;
  const saved = await resp.json();
  await page.waitForURL('**/pending-orders', { timeout: 10000 }).catch(() => {});
  await sleep(800);
  const draftAfter = await page.evaluate((k) => localStorage.getItem(k), `smartshop:order-draft:${f.shopId}`);
  await shot(page, 'r2-16-take-order-after');
  const pathAfter = new URL(page.url()).pathname;
  await page.context().close();

  const serverQty = saved.items?.[0]?.quantity ?? null;
  const draft = draftAfter ? JSON.parse(draftAfter) : null;
  const keptQty = draft?.lines?.find((l) => l.productId === product.id)?.quantity ?? null;
  const refused = qtyDuringSave === qtyAtSave;
  const correct = refused || serverQty === Number(qtyDuringSave) || keptQty === Number(qtyDuringSave);
  return {
    correct,
    summary: correct
      ? (refused ? 'Take Order refused the change while saving' : 'Take Order kept the change')
      : `Take Order: saved ${qtyAtSave}; while saving (${HOLD_MS} ms, Save ${saveDisabled ? 'disabled' : 'enabled'}) + was accepted ${plusAccepted}/3 times and the summary showed ${qtyDuringSave}; order #${saved.id} was saved with ${serverQty}, then the draft was cleared (${draftAfter ?? 'no draft'}) and the page moved to ${pathAfter}: the ${qtyDuringSave} is gone.`,
    details: { qtyAtSave, postedItems: posted?.items, saveButtonDisabled: saveDisabled, plusAcceptedWhileSaving: plusAccepted, qtyDuringSave, notesEditableWhileSaving: notesEditable, orderId: saved.id, serverQty, draftAfterSuccess: draft, pathAfter },
  };
}

await run(ID, async () => {
  const f = await createFirm('r216');
  const r = rand();
  const product = await createProduct(f.owner, `Maggi Masala ${r}`, 14, 500);
  const cust = await createCustomer(f.owner, `Sharma Kirana R216 ${r}`);
  await f.owner.put('/catalogue/settings', { enabled: true });

  const browser = await launch();
  try {
    const cat = await catalogueHalf(browser, f, product);
    const take = await takeOrderHalf(browser, f, product, cust);
    const correct = cat.correct && take.correct;
    verdict(ID, correct,
      correct
        ? `${cat.summary}; ${take.summary}.`
        : [cat, take].filter((h) => !h.correct).map((h) => h.summary).join(' ') + ' Expected the change refused while sending, or kept.',
      { catalogue: { correct: cat.correct, ...cat.details }, takeOrder: { correct: take.correct, ...take.details } });
  } finally {
    await browser.close();
  }
});
