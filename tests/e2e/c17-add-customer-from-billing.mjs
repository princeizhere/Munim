// C17: Add customer from the Billing page's customer picker (29 Oct 2026; button moved 30 Oct).
//
// The picker ("Select customer") has an Add customer button for those who may add customers
// (CUSTOMERS_MANAGE: Owner, Manager, Accountant), on the search box's row, to its right. It closes
// the picker and opens the Customers page's New Customer form alone, pre-filled from the search;
// Cancel brings the picker back with the search kept; on save the new customer is picked for the bill.
// Seed: products Atta (Rs 40) and Maggi (Rs 12), and Ram Traders with a mobile. Correct behaviour asserted:
// - (a) the Owner, with Atta ×3 and Maggi ×1 in the cart, opens Select customer: Add customer sits on
//   the search row (same height, to the right of the search box), not in the header. Typing a new name,
//   the empty list offers to add it, and Add customer closes the picker (gone from the page) and opens
//   New Customer alone with the name filled in. Cancel, and Esc, bring the picker back with the search kept;
// - (b) Ram Traders' mobile is refused with the server's message ("This phone number already belongs
//   to Ram Traders …") and the form stays open (the picker still closed); a new mobile saves: the form
//   closes, the bill shows the new customer, the cart is as it was, a toast says "Added … and picked it
//   for this bill", and the picker lists the new customer, picked;
// - (c) Save Bill makes the bill for the new customer, and the Customers page lists them;
// - (d) a search that's all digits fills Phone instead of Name;
// - (e) in Bills' Add Bill (photo reading stubbed), the review's picker adds a customer the same way:
//   the form opens alone over the review (picker closed, review still open), Cancel brings the picker
//   back over the review, and on save the review stays open with that customer picked; its bill is
//   theirs; a click on the picker's backdrop closes only the picker;
// - (f) a Cashier (no CUSTOMERS_MANAGE) sees no Add customer button, and no offer to add one;
// - (g) at phone width (390 px) the button, reading "Add", stays on the search row with a usable search
//   box; the picker and the form (alone) both fit the screen, nothing cut off. Since 2 Nov 2026 a phone's
//   bill is a sheet that the bill bar opens once the bill has a line, so Atta goes on it first and the
//   customer button is the sheet's.
import crypto from 'node:crypto';
import {
  Api, createCustomer, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, until, verdict, WEB,
  openPayment,
} from './lib.mjs';

const ID = 'C17';

/** A staff member of the firm with `role`. */
async function staff(f, role, name) {
  const email = `${role.toLowerCase()}-c17-${rand()}@verify.test`;
  const password = 'Stf-' + crypto.randomBytes(5).toString('hex');
  await f.owner.post('/people', { name, email, password, firms: [{ shopId: f.shopId, role }] });
  const api = new Api(f.shopId);
  await api.login(email, password);
  return { name, email, password, api };
}

/** A fresh 10-digit mobile. */
const mobile = () => '9' + String(crypto.randomInt(0, 1e9)).padStart(9, '0');

/** Whether anything in `el` sticks out of the screen sideways or is cut off (as C13, C15). */
const fitCheck = (el) => {
  const W = window.innerWidth;
  const all = [el, ...el.querySelectorAll('*')].filter((e) => e.getClientRects().length > 0);
  const name = (e) => `${e.tagName.toLowerCase()} "${(e.innerText || e.value || '').trim().slice(0, 30)}"`;
  const box = el.getBoundingClientRect();
  return {
    width: W,
    box: { left: Math.round(box.left), right: Math.round(box.right), top: Math.round(box.top), bottom: Math.round(box.bottom) },
    outside: all.filter((e) => {
      const b = e.getBoundingClientRect();
      return b.width > 0 && (b.left < -0.5 || b.right > W + 0.5);
    }).map(name),
    cut: all.filter((e) => e.scrollWidth > e.clientWidth + 1 && getComputedStyle(e).overflowX !== 'visible').map(name),
  };
};
const fits = (fit, height) => fit.outside.length === 0 && fit.cut.length === 0
  && fit.box.left >= 0 && fit.box.right <= fit.width && fit.box.top >= 0 && fit.box.bottom <= height;

const pickerOf = (page) => page.getByRole('dialog', { name: 'Select customer' });
const formOf = (page) => page.getByRole('dialog', { name: 'New Customer' });
const SEARCH = 'Search by name, phone, or city…';

/** Opens Billing with Atta ×3 and Maggi ×1 in the cart. */
async function billingWithCart(page, atta, maggi) {
  await page.goto(`${WEB}/billing`);
  await page.getByText(atta.name).first().click();
  const attaQty = page.getByLabel(`Quantity for ${atta.name}`);
  await attaQty.waitFor({ timeout: 15000 });
  await attaQty.fill('3');
  await attaQty.press('Tab');
  await page.getByText(maggi.name).first().click();
  await page.getByLabel(`Quantity for ${maggi.name}`).waitFor({ timeout: 15000 });
}

/** The cart as shown: each line's name and quantity box. */
async function cartLines(page) {
  const boxes = page.getByLabel(/^Quantity for /);
  const out = [];
  for (let i = 0; i < await boxes.count(); i++) {
    const box = boxes.nth(i);
    out.push(`${(await box.getAttribute('aria-label')).replace('Quantity for ', '')} × ${await box.inputValue()}`);
  }
  return out;
}

/**
 * Where the picker's Add customer sits: on the search box's row (same middle, same height), to its
 * right, below the header; its label and border colour (peach, #e9bfa8, as Save / Print).
 */
async function addRow(picker) {
  const btn = picker.getByRole('button', { name: 'Add customer', exact: true });
  // Measured once the picker has stopped moving: it slides in, and two boxes read mid-slide sit apart.
  let last = '';
  for (let i = 0; i < 20; i++) {
    const now = JSON.stringify([await picker.getByPlaceholder(SEARCH).boundingBox(), await btn.boundingBox()]);
    if (now === last) break;
    last = now;
    await new Promise((res) => setTimeout(res, 100));
  }
  const s = await picker.getByPlaceholder(SEARCH).boundingBox();
  const b = await btn.boundingBox();
  const h = await picker.getByRole('heading', { name: 'Select customer' }).boundingBox();
  const r = (x) => ({ x: Math.round(x.x), y: Math.round(x.y), w: Math.round(x.width), h: Math.round(x.height) });
  return {
    search: r(s), button: r(b),
    label: (await btn.innerText()).trim(),
    border: await btn.evaluate((el) => getComputedStyle(el).borderTopColor),
    buttons: await btn.count(),
    sameRow: Math.abs((s.y + s.height / 2) - (b.y + b.height / 2)) <= 1 && Math.abs(s.height - b.height) <= 1,
    rightOfSearch: b.x >= s.x + s.width,
    belowHeader: b.y >= h.y + h.height,
  };
}
const rowOk = (row, label) => row.buttons === 1 && row.sameRow && row.rightOfSearch && row.belowHeader
  && row.label === label && row.border === 'rgb(233, 191, 168)';

/** Whether the point at the middle of `loc` belongs to `loc` (it's on top, not under another dialog). */
const onTop = (loc) => loc.evaluate((el) => {
  const b = el.getBoundingClientRect();
  return el.contains(document.elementFromPoint(b.left + b.width / 2, b.top + Math.min(40, b.height / 2)));
});

await run(ID, async () => {
  const f = await createFirm('c17');
  const r = rand();
  const atta = await createProduct(f.owner, `Atta ${r}`, 40, 200, { unit: 'kg' });
  const maggi = await createProduct(f.owner, `Maggi ${r}`, 12, 200);
  const ramPhone = mobile();
  const ram = await createCustomer(f.owner, `Ram Traders ${r}`, ramPhone);
  const cashier = await staff(f, 'CASHIER', `Imran ${r}`);
  const newName = `Sharma Kirana ${r}`;
  const newPhone = mobile();

  const browser = await launch();
  try {
    // ── (a) The Owner: Add customer, Cancel and Esc ──
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await billingWithCart(page, atta, maggi);
    const cartBefore = await cartLines(page);

    await page.getByRole('button', { name: 'Walk-in Customer', exact: true }).click();
    const picker = pickerOf(page);
    await picker.waitFor({ timeout: 10000 });
    const search = picker.getByPlaceholder(SEARCH);
    const row = await addRow(picker);
    await sleep(300); // its fade-in, for the screenshot
    await shot(page, 'c17-a-picker');
    await search.fill(newName);
    const offer = picker.getByRole('button', { name: `Add "${newName}" as a new customer` });
    // The picker searches the server once typing pauses (300 ms), so the offer comes with its answer.
    await offer.waitFor({ timeout: 10000 }).catch(() => {});
    const offerShown = await offer.isVisible();
    await shot(page, 'c17-a-picker-no-match');
    const addBtn = picker.getByRole('button', { name: 'Add customer', exact: true });
    await addBtn.click();
    const form = formOf(page);
    await form.waitFor({ timeout: 10000 });
    // The picker is closed: not on the page at all, only the form.
    const pickerGone = await picker.count() === 0 && !(await picker.isVisible());
    const prefilledName = await form.getByLabel('Name').inputValue();
    const prefilledPhone = await form.getByLabel('Phone').inputValue();
    const formOnTop = await onTop(form);
    await shot(page, 'c17-a-form-alone');

    await form.getByRole('button', { name: 'Cancel' }).click();
    await form.waitFor({ state: 'hidden', timeout: 5000 });
    await picker.waitFor({ timeout: 5000 });
    const afterCancel = {
      picker: await picker.isVisible(), search: await search.inputValue(),
      focused: await search.evaluate((el) => el === document.activeElement),
    };

    // The offer under the empty list does the same.
    await offer.click();
    await form.waitFor({ timeout: 5000 });
    const offerPickerGone = await picker.count() === 0;
    const offerPrefill = await form.getByLabel('Name').inputValue();
    await page.keyboard.press('Escape');
    await form.waitFor({ state: 'hidden', timeout: 5000 });
    await sleep(200);
    const afterEsc = { picker: await picker.isVisible(), search: await search.inputValue() };
    const aOk = rowOk(row, 'Add customer') && offerShown && pickerGone && prefilledName === newName && prefilledPhone === ''
      && formOnTop && afterCancel.picker && afterCancel.search === newName && offerPickerGone && offerPrefill === newName
      && afterEsc.picker && afterEsc.search === newName;

    // ── (b) A used mobile is refused; a new one saves and is picked ──
    await addBtn.click();
    await form.waitFor({ timeout: 5000 });
    await form.getByLabel('Phone').fill(ramPhone);
    const [dupResp] = await Promise.all([
      page.waitForResponse((res) => res.url().endsWith('/api/v1/customers') && res.request().method() === 'POST'),
      form.getByRole('button', { name: 'Add to bill' }).click(),
    ]);
    const alert = form.getByRole('alert');
    await alert.waitFor({ timeout: 5000 });
    const dupMessage = (await alert.innerText()).trim();
    const dupStillOpen = await form.isVisible() && await picker.count() === 0;
    await shot(page, 'c17-b-duplicate-mobile');

    await form.getByLabel('Phone').fill(newPhone);
    const [okResp] = await Promise.all([
      page.waitForResponse((res) => res.url().endsWith('/api/v1/customers') && res.request().method() === 'POST'),
      form.getByRole('button', { name: 'Add to bill' }).click(),
    ]);
    const created = await okResp.json();
    await form.waitFor({ state: 'hidden', timeout: 5000 });
    await picker.waitFor({ state: 'hidden', timeout: 5000 });
    const toast = `Added ${newName} and picked it for this bill`;
    const toastShown = await page.getByText(toast).isVisible();
    const billCustomer = page.getByRole('button', { name: newName, exact: true });
    const billShowsCustomer = await billCustomer.isVisible();
    const cartAfter = await cartLines(page);
    await shot(page, 'c17-b-picked');

    await billCustomer.click();
    await picker.waitFor({ timeout: 5000 });
    // Before anything is typed the picker lists the recent customers (billed most recently, then A to Z).
    await picker.getByText('Recent customers', { exact: false }).waitFor({ timeout: 10000 }).catch(() => {});
    const pickerText = await picker.innerText();
    const listed = pickerText.includes(newName) && pickerText.includes('Recent customers');
    await page.keyboard.press('Escape');
    await picker.waitFor({ state: 'hidden', timeout: 5000 });
    const bOk = dupResp.status() === 400 && dupMessage === `This phone number already belongs to ${ram.name}` && dupStillOpen
      && okResp.status() === 201 && created.name === newName && created.phone === newPhone
      && toastShown && billShowsCustomer && listed
      && cartBefore.length === 2 && JSON.stringify(cartAfter) === JSON.stringify(cartBefore);

    // ── (c) Save Bill: the bill is the new customer's ──
    await openPayment(page);
    const [billResp] = await Promise.all([
      page.waitForResponse((res) => res.url().endsWith('/api/v1/bills') && res.request().method() === 'POST'),
      page.getByRole('button', { name: 'Save Bill' }).click(),
    ]);
    const saved = await billResp.json();
    const bill = await f.owner.get(`/bills/${saved.id}`);
    const qty = Object.fromEntries(bill.items.map((i) => [i.productId, Number(i.quantity)]));
    await page.goto(`${WEB}/customers`);
    const onCustomersPage = await page.getByText(newName, { exact: true }).first().waitFor({ timeout: 15000 })
      .then(() => true, () => false);
    const cOk = billResp.status() === 201 && bill.customerId === created.id && qty[atta.id] === 3 && qty[maggi.id] === 1
      && onCustomersPage;

    // ── (d) Digits go into Phone ──
    await page.goto(`${WEB}/billing`);
    await page.getByRole('button', { name: 'Walk-in Customer', exact: true }).click();
    await picker.waitFor({ timeout: 10000 });
    const digits = mobile();
    await search.fill(`${digits.slice(0, 5)} ${digits.slice(5)}`);
    await addBtn.click();
    await form.waitFor({ timeout: 5000 });
    const digitsPrefill = { name: await form.getByLabel('Name').inputValue(), phone: await form.getByLabel('Phone').inputValue() };
    await page.keyboard.press('Escape');
    await form.waitFor({ state: 'hidden', timeout: 5000 });
    await sleep(200);
    await page.keyboard.press('Escape');
    await picker.waitFor({ state: 'hidden', timeout: 5000 });
    const dOk = digitsPrefill.name === '' && digitsPrefill.phone === digits;

    // ── (e) Bills → Add Bill: the review's picker adds a customer too ──
    await page.route('**/api/v1/bills/parse-image', (route) => route.fulfill({
      status: 200, contentType: 'application/json',
      body: JSON.stringify([{ parsedName: 'atta', quantity: 2, unitPrice: null, sellingPrice: 40, productId: atta.id, matchedName: atta.name }]),
    }));
    await page.goto(`${WEB}/bills`);
    // Add Bill's own input (it takes PDF, Excel and CSV too since 3 Nov 2026), not Take photo's.
    await page.locator('input[type="file"]:not([capture])').setInputFiles({
      name: 'bill.png', mimeType: 'image/png', buffer: Buffer.from('89504e470d0a1a0a', 'hex'),
    });
    const review = page.getByRole('dialog').filter({ hasText: 'Review extracted bill' });
    await review.waitFor({ timeout: 15000 });
    const reviewCustomer = review.getByRole('button', { name: 'Walk-in Customer', exact: true });
    // A click on the picker's backdrop closes the picker, not the review under it.
    await reviewCustomer.click();
    await picker.waitFor({ timeout: 5000 });
    await page.mouse.click(4, 4);
    await picker.waitFor({ state: 'hidden', timeout: 5000 });
    const reviewAfterBackdrop = await review.isVisible();
    const guptaName = `Gupta Stores ${r}`;
    await reviewCustomer.click();
    await picker.waitFor({ timeout: 5000 });
    await search.fill(guptaName);
    // The form opens alone over the review (picker closed, review still open); Cancel brings the
    // picker back over the review, search kept.
    await addBtn.click();
    await form.waitFor({ timeout: 5000 });
    const reviewForm = { pickerGone: await picker.count() === 0, review: await review.isVisible(), onTop: await onTop(form) };
    await shot(page, 'c17-e-form-over-review');
    await form.getByRole('button', { name: 'Cancel' }).click();
    await form.waitFor({ state: 'hidden', timeout: 5000 });
    await picker.waitFor({ timeout: 5000 });
    const reviewCancel = { picker: await picker.isVisible(), search: await search.inputValue(), review: await review.isVisible() };
    await addBtn.click();
    await form.waitFor({ timeout: 5000 });
    // Read and typed into at once: the form opens already filled in (Bills is a heavy page).
    const guptaPrefill = await form.getByLabel('Name').inputValue();
    await form.getByLabel('Phone').fill(mobile());
    // A click inside the form doesn't reach the review under it as a click outside.
    await form.getByLabel('City').click();
    await form.getByLabel('City').fill('Indore');
    const [guptaResp] = await Promise.all([
      page.waitForResponse((res) => res.url().endsWith('/api/v1/customers') && res.request().method() === 'POST'),
      form.getByRole('button', { name: 'Add to bill' }).click(),
    ]);
    const gupta = await guptaResp.json();
    await form.waitFor({ state: 'hidden', timeout: 5000 });
    await picker.waitFor({ state: 'hidden', timeout: 5000 });
    const reviewStillOpen = await review.isVisible();
    const reviewPicked = await review.getByRole('button', { name: guptaName, exact: true }).isVisible();
    await shot(page, 'c17-e-add-bill-review');
    const [photoBillResp] = await Promise.all([
      page.waitForResponse((res) => res.url().endsWith('/api/v1/bills') && res.request().method() === 'POST'),
      review.getByRole('button', { name: 'Save Bill' }).click(),
    ]);
    const photoBill = await f.owner.get(`/bills/${(await photoBillResp.json()).id}`);
    const eOk = reviewAfterBackdrop && reviewForm.pickerGone && reviewForm.review && reviewForm.onTop
      && reviewCancel.picker && reviewCancel.search === guptaName && reviewCancel.review
      && guptaPrefill === guptaName && guptaResp.status() === 201 && reviewStillOpen
      && reviewPicked && photoBill.customerId === gupta.id;
    await ctx.close();

    // ── (f) A Cashier: no Add customer ──
    const cctx = await newContext(browser);
    const cp = await cctx.newPage();
    await signIn(cp, cashier.email, cashier.password);
    await cp.goto(`${WEB}/billing`);
    await cp.getByRole('button', { name: 'Walk-in Customer', exact: true }).click();
    const cpicker = pickerOf(cp);
    await cpicker.waitFor({ timeout: 15000 });
    await cpicker.getByPlaceholder(SEARCH).fill(`Nobody ${r}`);
    await cpicker.getByText(`No customers match "Nobody ${r}"`).waitFor({ timeout: 5000 });
    const cashierButtons = await cpicker.getByRole('button', { name: /add/i }).count();
    await shot(cp, 'c17-f-cashier');
    const fOk = cashierButtons === 0;
    await cctx.close();

    // ── (g) At phone width ──
    const phoneCtx = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const phone = await phoneCtx.newPage();
    await signIn(phone, f.email, f.password);
    await phone.goto(`${WEB}/billing`);
    await phone.getByText(atta.name).first().click();
    await phone.getByTestId('bill-bar').click();
    await phone.getByRole('dialog', { name: 'Active bill' }).waitFor({ timeout: 10000 });
    await sleep(400); // the sheet slides up
    const phoneCustomer = phone.getByRole('button', { name: 'Walk-in Customer', exact: true });
    await phoneCustomer.scrollIntoViewIfNeeded({ timeout: 15000 });
    await phoneCustomer.click();
    const ppicker = pickerOf(phone);
    await ppicker.waitFor({ timeout: 10000 });
    const pRow = await addRow(ppicker);
    await sleep(300); // its fade-in, for the screenshot
    await shot(phone, 'c17-g-phone-picker');
    const pSearch = ppicker.getByPlaceholder(SEARCH);
    await pSearch.fill(`Verma ${r}`);
    // The search box stays usable: wide enough, and what's typed is kept whole.
    const pSearchTyped = await pSearch.inputValue();
    const pAdd = ppicker.getByRole('button', { name: 'Add customer', exact: true });
    const pAddBox = await pAdd.boundingBox();
    const pickerFit = await ppicker.locator(':scope > div').first().evaluate(fitCheck);
    await shot(phone, 'c17-g-phone-picker-no-match');
    await pAdd.click();
    const pform = formOf(phone);
    await pform.waitFor({ timeout: 5000 });
    const phonePickerGone = await ppicker.count() === 0;
    const formFit = await pform.evaluate(fitCheck);
    const phoneFormOnTop = await onTop(pform);
    await shot(phone, 'c17-g-phone-form');
    const gOk = rowOk(pRow, 'Add') && pRow.search.w >= 200 && pSearchTyped === `Verma ${r}`
      && !!pAddBox && pAddBox.x >= 0 && pAddBox.x + pAddBox.width <= 390
      && fits(pickerFit, 844) && fits(formFit, 844) && phonePickerGone && phoneFormOnTop;
    await phoneCtx.close();

    // The Customers page and the API both have the two added.
    const all = await until(async () => {
      const list = (await f.owner.get('/customers?size=100')).content;
      return list.some((c) => c.id === created.id) && list.some((c) => c.id === gupta.id) ? list : null;
    }, 5000, 'the new customers');

    const details = {
      a: { row, offerShown, pickerGone, prefilledName, prefilledPhone, formOnTop, afterCancel, offerPickerGone, offerPrefill, afterEsc, aOk },
      b: { dupStatus: dupResp.status(), dupMessage, dupStillOpen, okStatus: okResp.status(), created: { id: created.id, name: created.name, phone: created.phone },
        toastShown, billShowsCustomer, listed, cartBefore, cartAfter, bOk },
      c: { billStatus: billResp.status(), billNumber: bill.billNumber, billCustomerId: bill.customerId, qty, onCustomersPage, cOk },
      d: { digits, digitsPrefill, dOk },
      e: { reviewAfterBackdrop, reviewForm, reviewCancel, guptaPrefill, guptaStatus: guptaResp.status(), reviewStillOpen, reviewPicked, photoBillCustomerId: photoBill.customerId, eOk },
      f: { cashierButtons, fOk },
      g: { pRow, pSearchTyped, pAddBox, pickerFit, formFit, phonePickerGone, phoneFormOnTop, gOk },
      customers: all.length,
    };
    const correct = aOk && bOk && cOk && dOk && eOk && fOk && gOk;
    verdict(ID, correct,
      correct
        ? `On Billing (Atta ×3, Maggi ×1 in the cart) Select customer shows Add customer on the search row, right of the search box. The Owner typed "${newName}" and Add customer closed the picker and opened New Customer alone with that name; Cancel and Esc brought the picker back, search kept. Ram Traders' mobile was refused ("${dupMessage}"); a new one saved, the form closed, the bill showed ${newName} with the cart unchanged and the toast "${toast}". Bill ${bill.billNumber} is theirs, and the Customers page lists them. A search of digits filled Phone. In Bills' Add Bill the form opened alone over the review, Cancel brought the picker back, and ${guptaName} was added and kept by the review; a backdrop click closed only the picker. A Cashier had no Add customer. At 390 px "Add" stays beside a usable search box, and the picker and the form fit.`
        : 'Adding a customer from the customer picker did not behave as expected.',
      details);
  } finally {
    await browser.close();
  }
});
