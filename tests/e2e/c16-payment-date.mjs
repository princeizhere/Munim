// C16: a date on Record Payment, Customers and Suppliers pages (29 Oct 2026).
//
// Record Payment has a Date field beside Amount: today each time the dialog opens; an earlier day
// can be picked, a later one can't (max is today). The payment is saved on that day (sent as
// `paidOn`) and Payment History lists it there.
//
// Seed: a customer with a Rs 500 bill made 10 days ago, a Rs 300 bill made yesterday and a Rs 200
// bill made today; a supplier with a Rs 1,000 purchase on credit. "Three days ago" is in India time.
// Correct behaviour asserted:
// - (a) Customers, on a computer: Date is on Amount's row, after it and the same height, set to
//   today with max today; a later day typed in is flagged and Record Payment stays off;
// - (b) a Rs 800 lump sum dated three days ago reaches yesterday's bill, and that's allowed (30 Oct
//   2026, the owner: "it would first clear the old dues; if some amount is left, then clear it from
//   newer dues"): no warning, and Record Payment is on. Since 2 Nov 2026 a lump sum lists no bills
//   (the owner: which ones it clears isn't listed), so there's no preview of the split and no note
//   about the newer bill; only a problem with the amount would show. It saves with `paidOn`, the toast names the day, the server has it on that
//   day (both bills cleared, today's left), its part on yesterday's bill is stored after that bill
//   was made, Payment History and the row's Last Paid show that day, and the dialog opens on today
//   again;
// - (c) Suppliers: the same Date beside Amount (today, max today); Rs 250 dated three days ago saves
//   with `paidOn`, the server has it on that day, and Payment History shows that day;
// - (d) at phone width (390 px), on both pages, Date sits under Amount at the same width, inside the
//   screen, with nothing in the dialog outside it;
// - (e) the server refuses a future day on both (400, "The payment date can't be in the future.").
import {
  createCustomer, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, sql, until, verdict, WEB,
} from './lib.mjs';

const ID = 'C16';

/** The day (yyyy-mm-dd) in India time `offset` days from now. */
const indiaDay = (offset) => new Date(Date.now() + offset * 86400000).toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });
const india = (instant) => new Date(instant).toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });
const today = indiaDay(0);
const threeDaysAgo = indiaDay(-3);
const tomorrow = indiaDay(1);

/** Clicks the button named `action` on the row of `name` (Customers or Suppliers list). */
async function openFromRow(page, name, action) {
  await page.getByText(name, { exact: true }).locator('xpath=..').getByRole('button', { name: action, exact: true })
    .click({ timeout: 20000 });
}

/** The open Record Payment dialog, its Amount and Date boxes. */
async function recordPayment(page, name, who) {
  await openFromRow(page, name, 'Record Payment');
  const dialog = page.getByRole('dialog').filter({ has: page.getByRole('heading', { name: 'Record Payment' }) });
  await dialog.waitFor({ timeout: 15000 });
  return { dialog, amount: dialog.locator(`#${who}-pay-amount`), date: dialog.locator(`#${who}-pay-date`) };
}

/** Where Date sits against Amount, and whether anything in the dialog leaves the screen. */
async function layout(page, { dialog, amount, date }) {
  // The dialog is centred and grows when the customer's unpaid bills come in: measure it once it's
  // still (the same for 300 ms), both boxes in one go.
  const ids = [await amount.getAttribute('id'), await date.getAttribute('id')];
  const measure = () => dialog.evaluate((overlay, [amountId, dateId]) => {
    const box = (id) => { const b = overlay.querySelector(`#${id}`).getBoundingClientRect(); return { x: b.x, y: b.y, width: b.width, height: b.height }; };
    return { a: box(amountId), d: box(dateId) };
  }, ids);
  let last = '';
  let since = Date.now();
  await until(async () => {
    const now = JSON.stringify(await measure());
    if (now !== last) { last = now; since = Date.now(); }
    return Date.now() - since >= 300;
  }, 15000, 'the dialog to settle');
  const { a, d } = JSON.parse(last);
  const W = page.viewportSize().width;
  const outside = await dialog.evaluate((overlay, width) => [...overlay.firstElementChild.querySelectorAll('*')]
    .filter((el) => { const b = el.getBoundingClientRect(); return b.width > 0 && (b.left < -0.5 || b.right > width + 0.5); })
    .map((el) => `${el.tagName.toLowerCase()} "${(el.innerText || el.value || '').trim().slice(0, 30)}"`), W);
  return {
    sideBySide: Math.abs(a.y - d.y) < 2 && d.x >= a.x + a.width - 1 && Math.abs(a.height - d.height) < 3,
    stacked: d.y >= a.y + a.height && Math.abs(d.x - a.x) < 2 && Math.abs(d.width - a.width) < 2,
    inside: d.x >= 0 && d.x + d.width <= W && a.x >= 0 && a.x + a.width <= W,
    outside,
    amount: a, date: d,
  };
}

/** The date Payment History writes for a payment made at `paidAt` ("26 Oct 2026"), and its month. */
const shown = (page, paidAt) => page.evaluate((at) => ({
  day: new Date(at).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' }),
  month: new Date(at).toLocaleDateString('en-IN', { month: 'long', year: 'numeric' }),
}), paidAt);

/** Saves the open dialog and returns the request body it sent. */
async function save(page, dialog, path) {
  const request = page.waitForRequest((r) => r.method() === 'POST' && new URL(r.url()).pathname.endsWith(path), { timeout: 15000 });
  const response = page.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname.endsWith(path), { timeout: 15000 });
  await dialog.getByRole('button', { name: 'Record Payment', exact: true }).click();
  const sent = JSON.parse((await request).postData() || '{}');
  const status = (await response).status();
  await dialog.waitFor({ state: 'detached', timeout: 15000 });
  return { sent, status };
}

/** The Payment History panel's text with every month opened. */
async function historyText(page, name, month) {
  await openFromRow(page, name, 'Payment History');
  const panel = page.locator('.fixed.inset-0').filter({ has: page.getByRole('heading', { name: 'Payment History' }) }).last();
  const monthButton = panel.getByRole('button', { name: new RegExp(month) });
  await monthButton.waitFor({ timeout: 15000 });
  await sleep(400); // the panel slides in
  await monthButton.click();
  await sleep(300);
  const text = (await panel.innerText()).replace(/\s+/g, ' ');
  return { panel, text };
}

await run(ID, async () => {
  const f = await createFirm('c16');
  const r = rand();
  const product = await createProduct(f.owner, `Chana ${r}`, 100, 100);
  const customer = await createCustomer(f.owner, `Shyam Stores ${r}`);
  const items = (quantity) => [{ productId: product.id, quantity }];
  const older = await f.owner.post('/bills', { customerId: customer.id, items: items(5), paidAmount: 0 });
  const newer = await f.owner.post('/bills', { customerId: customer.id, items: items(3), paidAmount: 0 });
  const todays = await f.owner.post('/bills', { customerId: customer.id, items: items(2), paidAmount: 0 });
  sql(`update bills set created_at = now() - interval '10 days' where id = ${older.id}`);
  sql(`update bills set created_at = now() - interval '1 day' where id = ${newer.id}`);
  const supplierName = `Agarwal Pulses ${r}`;
  const supplier = await f.owner.post('/suppliers', { name: supplierName });
  await f.owner.post('/purchases', { supplierId: supplier.id, items: [{ productId: product.id, quantity: 10, costPrice: 100, mrp: 150 }], paidAmount: 0 });

  // (e) The server refuses a future day.
  const future = {
    customer: await f.owner.post(`/customers/${customer.id}/payments`, { amount: 1, paymentMode: 'CASH', paidOn: tomorrow }, { okStatuses: [400] }),
    supplier: await f.owner.post(`/suppliers/${supplier.id}/payments`, { amount: 1, paymentMode: 'CASH', paidOn: tomorrow }, { okStatuses: [400] }),
  };
  const futureRefused = [future.customer, future.supplier].every((b) => b?.error === "The payment date can't be in the future.");

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);

    // ── (a) Customers: Date beside Amount, today, nothing later ──
    await page.goto(`${WEB}/customers`);
    let pay = await recordPayment(page, customer.name, 'customer');
    const customerLayout = await layout(page, pay);
    const customerDefault = { value: await pay.date.inputValue(), max: await pay.date.getAttribute('max') };
    await pay.amount.fill('400');
    await pay.date.fill(tomorrow);
    const submit = pay.dialog.getByRole('button', { name: 'Record Payment', exact: true });
    const laterFlagged = await pay.dialog.getByText("The date can't be later than today.").isVisible() && await submit.isDisabled();
    await shot(page, 'c16-customer-date-later');

    // ── (b) A lump sum dated three days ago may reach yesterday's bill: oldest first, then the newer ──
    await pay.date.fill(threeDaysAgo);
    await pay.amount.fill('800');
    await until(async () => submit.isEnabled(), 15000, 'Record Payment on');
    await sleep(500); // the customer's unpaid bills are in (Record Payment waits for them only bill by bill)
    // No list of what it pays, no note about the newer bill and no warning: just Record Payment, on.
    const reachText = {
      previews: await pay.dialog.locator('[data-testid^="payment-preview"]').count(),
      alerts: await pay.dialog.getByRole('alert').count(),
      billsListed: (await pay.dialog.innerText()).includes(newer.billNumber),
    };
    const reachAllowed = reachText.previews === 0 && reachText.alerts === 0 && !reachText.billsListed && await submit.isEnabled();
    await shot(page, 'c16-customer-reaches-newer-bill');
    const customerSave = await save(page, pay.dialog, `/customers/${customer.id}/payments`);
    const bills = {
      older: await f.owner.get(`/bills/${older.id}`), newer: await f.owner.get(`/bills/${newer.id}`), todays: await f.owner.get(`/bills/${todays.id}`),
    };
    const newerRow = bills.newer.payments?.[0];
    const toast = await page.getByText(/recorded for /).first().innerText({ timeout: 5000 }).catch(() => '');
    const [customerPayment] = await f.owner.get(`/customers/${customer.id}/payments`);
    const customerShown = await shown(page, customerPayment.paidAt);
    const customerHistory = await historyText(page, customer.name, customerShown.month);
    await shot(page, 'c16-customer-history');
    await page.keyboard.press('Escape');
    await page.goto(`${WEB}/customers`);
    const rowText = (await page.getByText(customer.name, { exact: true }).locator('xpath=..').innerText()).replace(/\s+/g, ' ');
    pay = await recordPayment(page, customer.name, 'customer');
    await pay.date.fill(indiaDay(-5));
    await pay.dialog.getByRole('button', { name: 'Cancel' }).click();
    pay = await recordPayment(page, customer.name, 'customer');
    const reopenedOnToday = (await pay.date.inputValue()) === today;
    await pay.dialog.getByRole('button', { name: 'Cancel' }).click();
    const customerOk = {
      layout: customerLayout.sideBySide && customerLayout.outside.length === 0,
      todayAndMax: customerDefault.value === today && customerDefault.max === today,
      laterFlagged,
      reachAllowed,
      sent: customerSave.status === 200 && customerSave.sent.paidOn === threeDaysAgo && customerSave.sent.amount === 800,
      toast: toast.includes(`recorded for ${customerShown.day}`),
      stored: india(customerPayment.paidAt) === threeDaysAgo && customerPayment.amount === 800,
      oldestFirst: bills.older.dueAmount === 0 && bills.newer.dueAmount === 0 && bills.todays.dueAmount === 200,
      rowAfterNewerBill: bills.newer.payments?.length === 1 && new Date(newerRow.paidAt) > new Date(bills.newer.createdAt),
      history: customerHistory.text.includes(`Rs. 800.00 ${customerShown.day}`),
      lastPaid: rowText.includes(customerShown.day),
      reopenedOnToday,
    };

    // ── (c) Suppliers: the same ──
    await page.goto(`${WEB}/suppliers`);
    pay = await recordPayment(page, supplierName, 'supplier');
    const supplierLayout = await layout(page, pay);
    const supplierDefault = { value: await pay.date.inputValue(), max: await pay.date.getAttribute('max') };
    await pay.amount.fill('250');
    await pay.date.fill(tomorrow);
    const supplierLaterFlagged = await pay.dialog.getByText("The date can't be later than today.").isVisible()
      && await pay.dialog.getByRole('button', { name: 'Record Payment', exact: true }).isDisabled();
    await pay.date.fill(threeDaysAgo);
    await shot(page, 'c16-supplier-dialog');
    const supplierSave = await save(page, pay.dialog, `/suppliers/${supplier.id}/payments`);
    const [supplierPayment] = await f.owner.get(`/suppliers/${supplier.id}/payments`);
    const supplierShown = await shown(page, supplierPayment.paidAt);
    const supplierHistory = await historyText(page, supplierName, supplierShown.month);
    await shot(page, 'c16-supplier-history');
    const supplierOk = {
      layout: supplierLayout.sideBySide && supplierLayout.outside.length === 0,
      todayAndMax: supplierDefault.value === today && supplierDefault.max === today,
      laterFlagged: supplierLaterFlagged,
      sent: supplierSave.status === 200 && supplierSave.sent.paidOn === threeDaysAgo && supplierSave.sent.amount === 250,
      stored: india(supplierPayment.paidAt) === threeDaysAgo && supplierPayment.amount === 250,
      history: supplierHistory.text.includes(`Rs. 250.00 ${supplierShown.day}`),
    };
    await ctx.close();

    // ── (d) At phone width ──
    const phoneCtx = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const phone = await phoneCtx.newPage();
    await signIn(phone, f.email, f.password);
    const phoneLayout = {};
    for (const [path, name, who] of [['customers', customer.name, 'customer'], ['suppliers', supplierName, 'supplier']]) {
      await phone.goto(`${WEB}/${path}`);
      const dialog = await recordPayment(phone, name, who);
      await sleep(300);
      phoneLayout[who] = { ...(await layout(phone, dialog)), value: await dialog.date.inputValue() };
      await shot(phone, `c16-${who}-phone`);
      await dialog.dialog.getByRole('button', { name: 'Cancel' }).click();
    }
    await phoneCtx.close();
    const phoneOk = Object.values(phoneLayout).every((l) => l.stacked && l.inside && l.outside.length === 0 && l.value === today);

    const details = {
      today, threeDaysAgo, future, customerOk, supplierOk, reachText, newerRow, newerBillMade: bills.newer.createdAt,
      toast, customerPayment, supplierPayment,
      customerHistory: customerHistory.text.slice(0, 400), supplierHistory: supplierHistory.text.slice(0, 400), rowText,
      customerLayout, supplierLayout, phoneLayout,
    };
    const correct = futureRefused && Object.values(customerOk).every(Boolean) && Object.values(supplierOk).every(Boolean) && phoneOk;
    verdict(ID, correct,
      correct
        ? `Record Payment showed Date beside Amount on Customers and Suppliers, set to today (${today}) with nothing later allowed; a Rs 800 lump sum dated three days ago was taken although it reached yesterday's bill (no warning and no list of bills; oldest first, its part on that bill stored after the bill was made); Rs 800 (customer) and Rs 250 (supplier) dated ${threeDaysAgo} were sent with paidOn, stored on that day and listed on it in Payment History (and the customer's Last Paid); the dialog reopened on today; at 390 px Date sat under Amount with nothing off screen; the server refused a future day.`
        : 'Record Payment\'s date did not behave as expected.',
      details);
  } finally {
    await browser.close();
  }
});
