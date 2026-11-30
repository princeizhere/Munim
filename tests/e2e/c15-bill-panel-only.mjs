// C15: a bill opens only in the Bills page's side panel (29 Oct 2026).
//
// The separate bill page (/bills/<id>) is gone. Every bill opens in the Bills page's panel, at
// /bills?bill=<id>, with everything the page had. Seed: one customer's three bills (A: Rs 400 on
// credit; B and C) and 12 newer walk-in bills, so A isn't on the list's first page. Correct
// behaviour asserted:
// - (a) the old address /bills/<A> becomes /bills?bill=<A> in its place (Back goes to the page
//   before, not to the old address) with A's panel open, though A isn't on the list's first page;
//   closing the panel takes ?bill= off the address without adding to the history;
// - (b) View bill in the customer's Bill History (Customers) opens A in the Bills panel with "Back
//   to Customers", and the browser's Back returns to Customers;
// - (c) as the Owner, each action works in the panel. Its footer (30 Oct 2026) has Edit, Print,
//   WhatsApp and PDF (icons named by their labels), and ⋯ More with Return items, Cancel bill and
//   Delete bill. Print opens the print dialog, PDF downloads the bill's PDF, Return items opens its
//   dialog, Edit opens the bill in Billing, Cancel bill cancels B
//   (its card marked Cancelled; its history panel says the Owner cancelled it; the card says
//   "Billed by" the Owner, as the status card with "Made by" went on 1 Nov 2026), and Delete bill
//   with a reason deletes C (Delete Bill off until the
//   required reason is given; panel closed, the reason kept with the deleted bill).
//   Record Payment isn't in the panel since 2 Nov 2026: it's an icon on the bill's row on the Bills
//   page (A found by searching its number), opening the Customers page's window started bill by bill
//   on A, for what's due on it. It saves one payment on A (due down; the bill's history panel,
//   /bills?history=<id>, says Received by the Owner). Its Date shows today and allows nothing later;
//   yesterday is picked and sent as `paidOn`. Once the server takes `paidOn` (being added on 29 Oct
//   2026; checked first through the API) the payment must be dated yesterday; until then it's dated
//   today, and the result notes it;
// - (d) a Cashier sees A with Print, WhatsApp and PDF only: no Edit, Record Payment or ⋯ More (no
//   Return items, Cancel bill or Delete bill), no Record Payment on A's row either (it's the
//   customer's, CUSTOMERS_MANAGE), and the payment in its history panel;
// - (e) at phone width (390 px) the panel fills the screen with nothing cut off or outside it, and
//   every action is on screen; Record Payment (from A's row) has Date under Amount, nothing cut off
//   (its list of unpaid bills ends a long label in "…" by design; A's number shows whole);
// - (f) the bill as its customer reads it (1 Nov 2026). Settings → Bills (6 Nov 2026): no UPI ID field
//   (owner, 21 Nov 2026: bills carry no UPI ID or pay QR); the terms save and are there after a reload. D (made after A, B and C, so its
//   customer owed Rs 550 before it) shows its card: only this bill's balance due, ₹30.00 (this bill
//   ₹40 − paid ₹10 in cash; never the customer's other dues, the owner, 1 Nov 2026: no "Total due" or
//   "Earlier due", and no "Left on this bill" row), the customer's area, the terms, and no UPI ID or
//   QR code anywhere in the panel. Print gives the 80 mm receipt by default (caught at the print
//   frame's print(): 80 mm wide, a page as long as the receipt, TOTAL, what was paid and this bill's
//   BALANCE DUE, no previous balance, the terms, no image, canvas, SVG or UPI ID). A4 prints the bill's PDF (1 Nov 2026): GET /bills/<id>/pdf answers a real PDF, printed
//   from a hidden frame (caught at that frame's print()); (f) runs in the full Chromium, which shows
//   PDFs in the page as Chrome does. A walk-in bill says "Walk-in Customer" and its balance due.
//   After Record Payment, A's card reads "Paid by Cash − ₹150.00" (no "today": it's dated yesterday)
//   and a balance due of ₹250.00.
import crypto from 'node:crypto';
import fs from 'node:fs';
import {
  Api, createCustomer, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, sql, until, verdict, WEB,
  openPayment,
} from './lib.mjs';

const ID = 'C15';

/** The status the server answered a GET with. */
async function status(api, url) {
  try {
    await api.get(url);
    return 200;
  } catch (err) {
    return Number(/ -> (\d+):/.exec(err.message)?.[1] ?? 0);
  }
}

/** A staff member of the firm with `role`. */
async function staff(f, role, name) {
  const email = `${role.toLowerCase()}-c15-${rand()}@verify.test`;
  const password = 'Stf-' + crypto.randomBytes(5).toString('hex');
  await f.owner.post('/people', { name, email, password, firms: [{ shopId: f.shopId, role }] });
  const api = new Api(f.shopId);
  await api.login(email, password);
  return { name, email, password, api };
}

/** The bill's side panel (BillPanel: a dialog named "Bill <number>"), once it shows the bill. */
async function billPanel(page, bill) {
  const panel = page.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
  await panel.getByRole('heading', { name: bill.billNumber }).waitFor({ timeout: 15000 });
  await sleep(400); // it slides in
  return panel;
}

/** A day in India, `yyyy-MM-dd`: today, or `days` from it. */
const indiaDay = (at, days = 0) => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata' })
  .format(new Date(new Date(at).getTime() + days * 86400000));

const onBill = (bill) => (u) => u.pathname === '/bills' && u.searchParams.get('bill') === String(bill.id);
const flat = (s) => s.replace(/\s+/g, ' ').trim();

/**
 * Whether anything in the panel's sheet sticks out of the screen or is cut off sideways (as C13, C14).
 * `ellipsisOk`: a label made to end in "…" when long (text-overflow: ellipsis) doesn't count as cut.
 */
const fitCheck = (sheet, { ellipsisOk = false } = {}) => {
  const W = window.innerWidth;
  const all = [...sheet.querySelectorAll('*')].filter((el) => el.getClientRects().length > 0);
  const name = (el) => `${el.tagName.toLowerCase()} "${(el.innerText || '').trim().slice(0, 30)}"`;
  return {
    width: W,
    sheetWidth: Math.round(sheet.getBoundingClientRect().width),
    outside: all.filter((el) => {
      const b = el.getBoundingClientRect();
      return b.width > 0 && (b.left < -0.5 || b.right > W + 0.5);
    }).map(name),
    cut: all.filter((el) => el.scrollWidth > el.clientWidth + 1 && getComputedStyle(el).overflowX !== 'visible'
      && !(ellipsisOk && getComputedStyle(el).textOverflow === 'ellipsis')).map(name),
  };
};

const OWNER_ACTIONS = ['Print', 'WhatsApp', 'PDF', 'Return Items', 'Edit', 'Cancel', 'Delete'];
/** The footer's buttons, by the name each has. */
const BUTTONS = { Print: 'Print', WhatsApp: 'Share on WhatsApp', PDF: 'Download PDF', Edit: 'Edit' };
/** ⋯ More's choices. */
const MENU = { 'Return Items': 'Return items', Cancel: 'Cancel bill', Delete: 'Delete bill' };

/** How many of each action the panel offers: its buttons, and ⋯ More's choices (opened and closed again). */
async function actionsIn(page, panel) {
  const found = {};
  for (const [k, name] of Object.entries(BUTTONS)) found[k] = await panel.getByRole('button', { name, exact: true }).count();
  // None in the panel since 2 Nov 2026 (it's on the bill's row): counted to be sure.
  found['Record Payment'] = await panel.getByRole('button', { name: /record payment/i }).count();
  const more = panel.getByRole('button', { name: 'More actions' });
  const items = [];
  if (await more.count()) {
    await more.click();
    const menu = page.getByRole('menu', { name: 'More actions' });
    await menu.waitFor({ timeout: 10000 });
    items.push(...(await menu.getByRole('menuitem').allInnerTexts()).map((t) => t.trim()));
    await more.click();
    await menu.waitFor({ state: 'detached', timeout: 10000 });
  }
  for (const [k, label] of Object.entries(MENU)) found[k] = items.filter((t) => t === label).length;
  return found;
}

/** Picks one of ⋯ More's choices. */
async function choose(page, panel, label) {
  await panel.getByRole('button', { name: 'More actions' }).click();
  await page.getByRole('menu', { name: 'More actions' }).getByRole('menuitem', { name: label }).click();
}

/**
 * Catches the bill's printing: printBill writes the bill into a hidden iframe and calls that frame's
 * print(), which is swapped here for one that keeps what would print (window.__printed), so no print
 * dialog opens. Each print adds its text, its @page rules, the receipt's width in px (80 mm is 302.4)
 * and what images, canvases and SVGs it has (a QR code would be one of them). A frame that loads an
 * address (A4's PDF, a blob: `src`) is left to `catchPdfPrints`: it keeps its first window, so a print()
 * swapped in here would be the one it calls.
 */
const catchPrints = (page) => page.evaluate(() => {
  window.__printed = [];
  new MutationObserver((records) => {
    for (const node of records.flatMap((r) => [...r.addedNodes])) {
      if (node.tagName !== 'IFRAME' || !node.contentWindow || node.getAttribute('src')) continue;
      const win = node.contentWindow;
      win.print = () => {
        const d = win.document;
        const paper = d.querySelector('.rcpt-paper');
        window.__printed.push({
          text: d.body.innerText,
          pageRules: [...d.querySelectorAll('style')].flatMap((s) => s.textContent.match(/@page\s*\{[^}]*\}/g) ?? []),
          receipt: !!paper,
          paperWidth: paper ? Math.round(paper.getBoundingClientRect().width * 10) / 10 : null,
          images: d.querySelectorAll('img').length,
          canvases: d.querySelectorAll('canvas').length,
          svgs: d.querySelectorAll('svg').length,
          html: d.documentElement.outerHTML,
        });
      };
    }
  }).observe(document.body, { childList: true });
});

/** Prints the bill from its panel's Print dialog on 80 mm paper (`paper`); returns what was printed. */
async function printFrom(page, panel, paper) {
  const before = await page.evaluate(() => window.__printed.length);
  await panel.getByRole('button', { name: 'Print', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Print bill' });
  const radio = dialog.getByRole('radio', { name: paper });
  const preset = (await radio.getAttribute('aria-checked')) === 'true';
  await radio.click();
  await dialog.getByRole('button', { name: 'Print', exact: true }).click();
  await until(async () => (await page.evaluate(() => window.__printed.length)) > before, 10000, `the ${paper} print`);
  return { preset, ...(await page.evaluate((i) => window.__printed[i], before)) };
}

/**
 * Prints `bill` on A4 from its panel's Print dialog: its PDF from the server, printed from a hidden
 * frame. A frame's print() is swapped in every frame of the context (`catchPdfPrints`) for one that
 * keeps the frame's address (window.__pdfPrints). Returns the PDF's answer and what was printed.
 */
async function printA4From(page, panel, bill) {
  const before = await page.evaluate(() => (window.__pdfPrints ?? []).length);
  await panel.getByRole('button', { name: 'Print', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Print bill' });
  const radio = dialog.getByRole('radio', { name: 'A4' });
  const preset = (await radio.getAttribute('aria-checked')) === 'true';
  await radio.click();
  const [pdf] = await Promise.all([
    page.waitForResponse((q) => new URL(q.url()).pathname === `/api/v1/bills/${bill.id}/pdf`, { timeout: 15000 }),
    dialog.getByRole('button', { name: 'Print', exact: true }).click(),
  ]);
  await until(async () => (await page.evaluate(() => (window.__pdfPrints ?? []).length)) > before, 10000, 'the A4 print');
  const body = await pdf.body();
  return {
    preset, status: pdf.status(), type: pdf.headers()['content-type'], head: body.subarray(0, 5).toString(), size: body.length,
    printed: await page.evaluate((i) => window.__pdfPrints[i], before),
    frames: await page.evaluate(() => [...document.querySelectorAll('iframe')].map((f) => f.src)),
  };
}

/** For printA4From: every frame's print() keeps the frame's address in the page's window.__pdfPrints. */
const catchPdfPrints = (ctx) => ctx.addInitScript(() => {
  if (window === window.top) return;
  window.print = () => { (window.top.__pdfPrints ||= []).push(location.href); };
});

/** Whether the panel has anything that could be a pay QR code: an image, a canvas, a large SVG, or a QR/UPI/scan label. */
const qrLike = (sheet) => ({
  images: sheet.querySelectorAll('img').length,
  canvases: sheet.querySelectorAll('canvas').length,
  bigSvgs: [...sheet.querySelectorAll('svg')].filter((s) => s.getBoundingClientRect().width > 48).length,
  labels: [...sheet.querySelectorAll('[aria-label],[alt],[title]')]
    .map((el) => el.getAttribute('aria-label') || el.getAttribute('alt') || el.getAttribute('title'))
    .filter((t) => /\b(qr|upi|scan)\b/i.test(t)),
});

/** The bills list's row of `bill`, found by searching its number (it may not be on the first page). */
async function rowOf(page, bill) {
  await page.goto(`${WEB}/bills`);
  await page.getByPlaceholder('Search bills by bill # or customer name...').fill(bill.billNumber);
  const row = page.locator('div', { hasText: `#${bill.billNumber}` })
    .filter({ has: page.getByRole('button', { name: `History of ${bill.billNumber}` }) }).last();
  await row.getByRole('button', { name: `History of ${bill.billNumber}` }).waitFor({ timeout: 20000 });
  return row;
}

/**
 * Record Payment from the bill's row (2 Nov 2026): the Customers page's window, started bill by bill
 * on this bill for what's due on it. Returns the dialog, its Amount and Date.
 */
async function recordPaymentFromRow(page, bill) {
  const row = await rowOf(page, bill);
  await row.getByRole('button', { name: `Record payment for ${bill.billNumber}` }).click({ timeout: 15000 });
  const dialog = page.getByRole('dialog').filter({ has: page.getByRole('heading', { name: 'Record Payment' }) });
  await dialog.waitFor({ timeout: 15000 });
  return { dialog, amount: dialog.locator('#customer-pay-amount'), date: dialog.locator('#customer-pay-date') };
}

/** The bill's history panel (BillHistoryPanel), opened by its address: its Payment History's text. */
async function paymentsOf(page, bill) {
  await page.goto(`${WEB}/bills?history=${bill.id}`);
  const payments = page.getByRole('dialog', { name: `History of bill ${bill.billNumber}` }).getByTestId('bill-payments');
  await payments.waitFor({ timeout: 15000 });
  return payments.innerText();
}

await run(ID, async () => {
  const f = await createFirm('c15');
  const r = rand();
  const cashier = await staff(f, 'CASHIER', `Imran ${r}`);
  const atta = await createProduct(f.owner, `Atta ${r}`, 40, 200, { unit: 'kg' });
  const ram = await createCustomer(f.owner, `Ram Traders ${r}`);
  const credit = (quantity) => ({ customerId: ram.id, items: [{ productId: atta.id, quantity }], paidAmount: 0 });
  const billA = await f.owner.post('/bills', credit(10)); // Rs 400, all due
  const billB = await f.owner.post('/bills', credit(2));
  const billC = await f.owner.post('/bills', { ...credit(3), paidAmount: 50, paymentMode: 'CASH' });
  // A was made two days ago, so its payment can be dated yesterday.
  sql(`update bills set created_at = created_at - interval '2 days' where id = ${billA.id}`);
  const yesterday = indiaDay(Date.now(), -1);
  // Does the server take a payment's date yet (`paidOn`, being added on 29 Oct 2026)? Asked on a
  // bill of its own, also two days old.
  const billD = await f.owner.post('/bills', credit(1));
  sql(`update bills set created_at = created_at - interval '2 days' where id = ${billD.id}`);
  let paidOnProbe;
  try {
    await f.owner.post(`/bills/${billD.id}/payments`, { amount: 10, paymentMode: 'CASH', paidOn: yesterday });
    const paidAt = (await f.owner.get(`/bills/${billD.id}`)).payments?.[0]?.paidAt;
    paidOnProbe = { paidAt, takesPaidOn: !!paidAt && indiaDay(paidAt) === yesterday };
  } catch (err) {
    paidOnProbe = { error: err.message.slice(0, 200), takesPaidOn: false };
  }
  let walkIn;
  for (let i = 0; i < 12; i++) {
    const w = await f.owner.post('/bills', { items: [{ productId: atta.id, quantity: 1 }], paidAmount: 40, paymentMode: 'CASH' });
    walkIn ??= w;
  }
  const reason = `Entered twice ${r}`;

  const browser = await launch();
  // (f)'s browser: the full Chromium, which prints an A4 bill's PDF from a frame as Chrome does.
  let pdfBrowser = null;
  try {
    const ctx = await newContext(browser, { acceptDownloads: true });
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    const start = new URL(page.url()).pathname; // where signing in landed (Billing)

    // ── (a) The old address ──
    await page.goto(`${WEB}/bills/${billA.id}`);
    await page.waitForURL(onBill(billA), { timeout: 15000 });
    let panel = await billPanel(page, billA);
    // The list behind has loaded its first page, and A's row isn't on it: only the panel shows A.
    const listed = () => page.evaluate((n) => {
      const numbers = [...document.querySelectorAll('div.text-primary')]
        .filter((d) => !d.closest('[role="dialog"]') && /^#\S+$/.test(d.textContent.trim()));
      return { rows: numbers.length, a: numbers.filter((d) => d.textContent.trim() === n).length };
    }, `#${billA.billNumber}`);
    const list = await until(async () => { const l = await listed(); return l.rows > 0 && l; }, 20000, 'the list behind the panel');
    await shot(page, 'c15-a-old-address');
    const historyOpen = await page.evaluate(() => history.length);
    await panel.getByRole('button', { name: 'Close' }).click();
    await page.waitForURL((u) => u.pathname === '/bills' && !u.searchParams.has('bill'), { timeout: 15000 });
    const historyClosed = await page.evaluate(() => history.length);
    // The address changes a moment before the page does (react-router renders it in a transition).
    const panelsLeft = await until(async () => (await page.getByRole('dialog').count()) === 0, 5000, 'the panel to close')
      .then(() => 0, async () => page.getByRole('dialog').count());
    await page.goBack();
    await page.waitForURL((u) => u.pathname !== '/bills', { timeout: 15000 });
    const backTo = new URL(page.url()).pathname;
    const oldAddress = { listRows: list.rows, listRowsForA: list.a, historyOpen, historyClosed, panelsLeft, start, backTo };
    const oldAddressOk = list.rows === 10 && list.a === 0 && historyClosed === historyOpen && panelsLeft === 0 && backTo === start;

    // ── (b) From Customers ──
    await page.goto(`${WEB}/customers`);
    await page.getByText(ram.name, { exact: true }).locator('xpath=..').getByRole('button', { name: 'Bill History' })
      .click({ timeout: 20000 });
    const history = page.locator('.fixed.inset-0').filter({ has: page.getByRole('heading', { name: 'Bill History' }) }).last();
    const months = history.getByRole('button', { name: /\d+ bills?\b/ });
    await months.first().waitFor({ timeout: 15000 });
    const rowA = history.getByTestId('bill-row').filter({ hasText: billA.billNumber });
    for (let m = 0; m < await months.count() && !(await rowA.count()); m++) {
      await months.nth(m).click();
      await sleep(1200);
    }
    await rowA.getByRole('button', { name: 'View bill' }).click({ timeout: 15000 });
    await page.waitForURL(onBill(billA), { timeout: 15000 });
    panel = await billPanel(page, billA);
    const backToCustomers = await panel.getByRole('button', { name: 'Back to Customers' }).count() === 1;
    await shot(page, 'c15-b-from-customers');
    await page.goBack();
    await page.waitForURL((u) => u.pathname === '/customers', { timeout: 15000 });
    const customersBack = await page.getByText(ram.name, { exact: true }).waitFor({ timeout: 15000 }).then(() => true, () => false);
    const fromElsewhereOk = backToCustomers && customersBack;

    // ── (c) Each action, as the Owner ──
    await page.goto(`${WEB}/bills?bill=${billA.id}`);
    panel = await billPanel(page, billA);
    const ownerButtons = await actionsIn(page, panel);
    // Who made it, on the bill itself (the status card with "Made by" went on 1 Nov 2026).
    const madeBy = (await panel.innerText()).includes('Billed by Owner c15');

    // Print: the print dialog opens.
    await panel.getByRole('button', { name: 'Print', exact: true }).click();
    const printDialog = page.getByRole('dialog', { name: 'Print bill' });
    const printOpens = await printDialog.waitFor({ timeout: 10000 }).then(() => true, () => false);
    await shot(page, 'c15-c-print');
    await printDialog.getByRole('button', { name: 'Cancel' }).click();

    // PDF: downloads the bill's PDF.
    const [download] = await Promise.all([
      page.waitForEvent('download', { timeout: 20000 }),
      panel.getByRole('button', { name: 'Download PDF', exact: true }).click(),
    ]);
    const pdfPath = await download.path();
    const pdfHead = pdfPath ? fs.readFileSync(pdfPath).subarray(0, 5).toString() : '';
    const pdfOk = pdfHead === '%PDF-' && download.suggestedFilename() === `Bill-${billA.billNumber.replace(/[^A-Za-z0-9-]/g, '-')}.pdf`;

    // Record Payment, from A's row (2 Nov 2026; the panel has none): Rs 150, once, dated yesterday (the
    // Date shows today, and nothing later); the window starts bill by bill on A, with A's Rs 400 due.
    const posts = [];
    page.on('request', (q) => {
      if (q.method() === 'POST' && new URL(q.url()).pathname === `/api/v1/customers/${ram.id}/payments`) posts.push(q.postDataJSON());
    });
    const pay = await recordPaymentFromRow(page, billA);
    const today = indiaDay(Date.now());
    const date = { shown: await pay.date.inputValue(), max: await pay.date.getAttribute('max'), today, amountShown: await pay.amount.inputValue() };
    await pay.amount.fill('150');
    await pay.date.fill(yesterday);
    await shot(page, 'c15-c-payment-date');
    await pay.dialog.getByRole('button', { name: 'Record Payment', exact: true }).click();
    await pay.dialog.waitFor({ state: 'detached', timeout: 15000 });
    // The bill's card (1 Nov 2026): "Paid by Cash − ₹150.00" ("today" only for a payment made today), and
    // its balance due.
    await page.goto(`${WEB}/bills?bill=${billA.id}`);
    panel = await billPanel(page, billA);
    const paidRow = `Paid by Cash${paidOnProbe.takesPaidOn ? '' : ' today'} − ₹150.00`;
    await until(async () => flat(await panel.innerText()).includes(paidRow), 15000, 'payment in the panel');
    const dueAfterPay = flat(await panel.getByTestId('bill-due').innerText());
    await shot(page, 'c15-c-paid');
    // Who took it: in the bill's history panel since 30 Oct 2026.
    const receivedBy = (await paymentsOf(page, billA)).includes('Received by Owner c15');
    const afterPay = await f.owner.get(`/bills/${billA.id}`);
    date.sent = posts[0]?.paidOn ?? null;
    date.storedDay = afterPay.payments?.[0]?.paidAt ? indiaDay(afterPay.payments[0].paidAt) : null;
    // A past date is checked only once the server takes it; until then the payment is dated today.
    date.storedChecked = paidOnProbe.takesPaidOn;
    const dateOk = date.shown === today && date.max === today && date.sent === yesterday
      && (!paidOnProbe.takesPaidOn || date.storedDay === yesterday);
    const sent = posts[0] ?? null;
    const payOk = posts.length === 1 && sent.allocation === 'BILL_BY_BILL' && sent.billId === billA.id && sent.amount === 150
      && date.amountShown === '400' && /Balance due/i.test(dueAfterPay) && dueAfterPay.includes('₹250.00')
      && Number(afterPay.paidAmount) === 150 && Number(afterPay.dueAmount) === 250
      && (afterPay.payments ?? []).length === 1 && dateOk && receivedBy;

    // Return items: its dialog opens (closed again without returning).
    await page.goto(`${WEB}/bills?bill=${billA.id}`);
    panel = await billPanel(page, billA);
    await choose(page, panel, 'Return items');
    const returnDialog = page.getByRole('dialog', { name: 'Return items' });
    const returnOpens = await returnDialog.waitFor({ timeout: 10000 }).then(() => true, () => false);
    await shot(page, 'c15-c-return-items');
    await returnDialog.getByRole('button', { name: 'Close' }).click();
    await returnDialog.waitFor({ state: 'detached', timeout: 10000 });

    // Edit: Billing opens with the bill to update; Back returns to its panel.
    await panel.getByRole('button', { name: 'Edit', exact: true }).click();
    await page.waitForURL((u) => u.pathname === '/billing', { timeout: 15000 });
    // Update Bill sits in the Payment sheet since 11 Nov 2026: the bill shows "Editing bill <number>", and Payment opens it.
    const editOpens = await page.getByText(`Editing bill ${billA.billNumber}`).first().waitFor({ timeout: 15000 })
      .then(() => openPayment(page)).then(() => page.getByRole('button', { name: 'Update Bill' }).waitFor({ timeout: 5000 }))
      .then(() => true, () => false);
    await page.goBack();
    await page.waitForURL(onBill(billA), { timeout: 15000 });
    const editBackOk = await billPanel(page, billA).then(() => true, () => false);

    // Cancel B.
    await page.goto(`${WEB}/bills?bill=${billB.id}`);
    panel = await billPanel(page, billB);
    await choose(page, panel, 'Cancel bill');
    const cancelDialog = page.getByRole('dialog', { name: 'Cancel this bill?' });
    await cancelDialog.getByRole('button', { name: 'Cancel Bill' }).click();
    // The card marks it Cancelled with nothing due; who cancelled it is in the bill's history panel.
    await until(async () => flat(await panel.innerText()).includes('Nothing is due on a cancelled bill.'), 15000, 'cancelled in the panel');
    const cancelledText = flat(await panel.getByTestId('bill-due').innerText());
    const afterCancel = await f.owner.get(`/bills/${billB.id}`);
    const cancelMenuLeft = (await actionsIn(page, panel)).Cancel;
    await shot(page, 'c15-c-cancelled');
    await page.goto(`${WEB}/bills?history=${billB.id}`);
    const bHistory = page.getByRole('dialog', { name: `History of bill ${billB.billNumber}` }).getByTestId('bill-history');
    await bHistory.waitFor({ timeout: 15000 });
    const cancelledBy = /Owner c15\s+(?:\w+\s+)?cancelled the bill/.test(flat(await bHistory.innerText()));
    const cancelOk = afterCancel.status === 'CANCELLED' && cancelledText.includes('CANCELLED') && cancelMenuLeft === 0 && cancelledBy;

    // Delete C, with a reason (required: Delete Bill is off until it's given).
    await page.goto(`${WEB}/bills?bill=${billC.id}`);
    panel = await billPanel(page, billC);
    await choose(page, panel, 'Delete bill');
    const deleteDialog = page.getByRole('dialog', { name: 'Delete this bill?' });
    const confirmDelete = deleteDialog.getByRole('button', { name: 'Delete Bill' });
    const offUntilReason = await confirmDelete.isDisabled();
    await deleteDialog.getByLabel('Reason for deleting').fill(reason);
    const onWithReason = await confirmDelete.isEnabled();
    await shot(page, 'c15-c-delete-reason');
    await confirmDelete.click();
    await page.getByText(`Bill ${billC.billNumber} deleted`).waitFor({ timeout: 15000 });
    await page.waitForURL((u) => u.pathname === '/bills' && !u.searchParams.has('bill'), { timeout: 15000 });
    // As in (a): the address changes a moment before the panel goes.
    const panelGone = await until(async () => (await page.getByRole('dialog', { name: `Bill ${billC.billNumber}` }).count()) === 0,
      5000, 'the deleted bill\'s panel to close').then(() => true, () => false);
    const deletedStatus = await status(f.owner, `/bills/${billC.id}`);
    const deletedEntry = (await f.owner.get(`/bills/deleted?q=${encodeURIComponent(billC.billNumber)}`)).content[0];
    const deletedBill = deletedEntry ? await f.owner.get(`/bills/deleted/${deletedEntry.id}`) : null;
    const deleteOk = offUntilReason && onWithReason && panelGone && deletedStatus === 404 && deletedBill?.reason === reason;

    const actions = { ownerButtons, madeBy, printOpens, pdfHead, pdfName: download.suggestedFilename(), pdfOk, posts: posts.length,
      date, paidOnProbe, receivedBy, sent, dueAfterPay,
      afterPay: { paid: afterPay.paidAmount, due: afterPay.dueAmount }, payOk, returnOpens, editOpens, editBackOk,
      cancelledBy, cancelOk, offUntilReason, onWithReason, deletedStatus, deletedReason: deletedBill?.reason ?? null, deleteOk };
    const actionsOk = OWNER_ACTIONS.every((n) => ownerButtons[n] === 1) && ownerButtons['Record Payment'] === 0 && madeBy && printOpens && pdfOk && payOk && returnOpens
      && editOpens && editBackOk && cancelOk && deleteOk;
    await ctx.close();

    // ── (d) The Cashier ──
    const cctx = await newContext(browser);
    const cpage = await cctx.newPage();
    await signIn(cpage, cashier.email, cashier.password);
    await cpage.goto(`${WEB}/bills?bill=${billA.id}`);
    const cpanel = await billPanel(cpage, billA);
    const cashierButtons = await actionsIn(cpage, cpanel);
    cashierButtons.More = await cpanel.getByRole('button', { name: 'More actions' }).count();
    await shot(cpage, 'c15-d-cashier');
    // Nor on A's row: Record Payment is the customer's (CUSTOMERS_MANAGE), which a Cashier hasn't.
    cashierButtons.RowPayment = await (await rowOf(cpage, billA)).getByRole('button', { name: `Record payment for ${billA.billNumber}` }).count();
    const cashierPayments = await paymentsOf(cpage, billA);
    const cashierOk = ['Print', 'WhatsApp', 'PDF'].every((n) => cashierButtons[n] === 1)
      && ['Return Items', 'Edit', 'Cancel', 'Delete', 'Record Payment', 'More', 'RowPayment'].every((n) => cashierButtons[n] === 0)
      && cashierPayments.includes('Received by Owner c15');
    await cctx.close();

    // ── (e) At phone width ──
    const phoneCtx = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const phone = await phoneCtx.newPage();
    await signIn(phone, f.email, f.password);
    await phone.goto(`${WEB}/bills/${billA.id}`);
    await phone.waitForURL(onBill(billA), { timeout: 15000 });
    const ppanel = await billPanel(phone, billA);
    const fit = await ppanel.evaluate(fitCheck);
    const offScreen = [];
    for (const name of [...Object.values(BUTTONS), 'More actions']) {
      const box = await ppanel.getByRole('button', { name, exact: true }).boundingBox();
      if (!box || box.x < 0 || box.x + box.width > 390 || box.y < 0 || box.y + box.height > 844) offScreen.push(name);
    }
    await shot(phone, 'c15-e-phone');
    // Record Payment on the phone, from A's row: Amount, then Date under it, nothing cut off.
    const ppay = await recordPaymentFromRow(phone, billA);
    await sleep(400);
    const amountBox = await ppay.amount.boundingBox();
    const dateBox = await ppay.date.boundingBox();
    const payStacked = !!amountBox && !!dateBox && dateBox.y >= amountBox.y + amountBox.height;
    // The window's list of unpaid bills ends a long label in "…" (by design); A's number itself shows whole.
    const payFit = await ppay.dialog.evaluate(fitCheck, { ellipsisOk: true });
    payFit.numberWhole = await ppay.dialog.evaluate((overlay, number) => {
      const label = [...overlay.querySelectorAll('[role="radio"] span.truncate')].find((el) => el.textContent.startsWith(number));
      if (!label) return false;
      const range = document.createRange();
      range.selectNodeContents(label.firstChild);
      return range.getBoundingClientRect().right <= label.getBoundingClientRect().right + 0.5;
    }, billA.billNumber);
    await ppay.date.scrollIntoViewIfNeeded();
    await shot(phone, 'c15-e-phone-payment');
    const phoneOk = fit.sheetWidth === fit.width && fit.outside.length === 0 && fit.cut.length === 0 && offScreen.length === 0
      && payStacked && payFit.outside.length === 0 && payFit.cut.length === 0 && payFit.numberWhole;
    await phoneCtx.close();

    // ── (f) Settings → Bills: the terms (no UPI ID since 21 Nov 2026); the bill's card and its 80 mm print ──
    const terms = `Goods once sold will not be taken back.\nInterest after 30 days ${r}.`;
    pdfBrowser = await launch({ pdfViewer: true });
    const sctx = await newContext(pdfBrowser);
    await catchPdfPrints(sctx);
    const spage = await sctx.newPage();
    await signIn(spage, f.email, f.password);
    // The terms are in Settings' own Bills section since 6 Nov 2026, opened from its tile; no UPI ID field there.
    await spage.goto(`${WEB}/settings`);
    await spage.getByTestId('settings-item-bills').click({ timeout: 15000 });
    const termsField = spage.getByLabel('Terms on bills');
    await termsField.waitFor({ timeout: 15000 });
    const noUpiField = (await spage.getByLabel('UPI ID for bills').count()) === 0;
    const shopPuts = [];
    spage.on('request', (q) => {
      if (q.method() === 'PUT' && new URL(q.url()).pathname === '/api/v1/shop') shopPuts.push(q.postDataJSON());
    });
    // The terms: saved (the section is always editable; Save shows once something changed), and still there after a reload.
    await termsField.fill(terms);
    const counter = flat(await spage.locator('#shop-bill-terms-count').innerText());
    const [saveReply] = await Promise.all([
      spage.waitForResponse((q) => q.request().method() === 'PUT' && new URL(q.url()).pathname === '/api/v1/shop', { timeout: 15000 }),
      spage.getByRole('button', { name: 'Save Bills' }).click(),
    ]);
    const savedToast = await spage.getByText('Bill settings saved').waitFor({ timeout: 10000 }).then(() => true, () => false);
    await spage.reload();
    await termsField.waitFor({ timeout: 15000 });
    await until(async () => (await termsField.inputValue()) === terms, 10000, 'the terms after a reload').catch(() => {});
    const kept = { terms: await termsField.inputValue() };
    await shot(spage, 'c15-f-settings-saved');
    const firmAfter = (await f.owner.get('/auth/me')).selectedFirm;
    const settings = {
      noUpiField, counter, saveStatus: saveReply.status(), sent: shopPuts.at(-1) ?? null,
      savedToast, kept, server: { upiId: firmAfter.upiId ?? null, billTerms: firmAfter.billTerms },
    };
    const settingsOk = noUpiField && counter === `${terms.length}/500` && saveReply.status() === 200
      && settings.sent?.billTerms === terms && !('upiId' in (settings.sent ?? {}))
      && savedToast && kept.terms === terms && firmAfter.upiId === undefined && firmAfter.billTerms === terms;

    // D's card: the customer owed Rs 550 before it (A, B and C), but it shows only this bill's balance due
    // (this bill less what was paid; the owner, 1 Nov 2026), with no "Left on this bill" row; the terms at
    // its foot; never the UPI ID, and no QR code anywhere.
    await spage.goto(`${WEB}/bills?bill=${billD.id}`);
    const dpanel = await billPanel(spage, billD);
    await catchPrints(spage);
    const due = flat(await dpanel.getByTestId('bill-due').innerText());
    const dText = flat(await dpanel.innerText());
    const dPaid = `Paid by Cash${paidOnProbe.takesPaidOn ? '' : ' today'} − ₹10.00`;
    const qr = await dpanel.evaluate(qrLike);
    const card = { due, paidRow: dText.includes(dPaid), leftRow: dText.includes('Left on this bill'),
      terms: dText.includes(flat(terms)), upiShown: /upi:\/\//i.test(dText), qr };
    await shot(spage, 'c15-f-card-total-due');
    const cardOk = /^Ram Traders \S+ Indore · /.test(due) && /Balance due/i.test(due) && due.includes('₹30.00')
      && !/Total due|Earlier due/i.test(due) && !due.includes('₹580') && due.includes('This bill ₹40') && due.includes('− Paid · Cash ₹10')
      && card.paidRow && !card.leftRow && card.terms && !card.upiShown
      && qr.images === 0 && qr.canvases === 0 && qr.bigSvgs === 0 && qr.labels.length === 0;

    // Print: the 80 mm receipt by default (one page as long as the receipt, this bill's balance due only, no QR
    // code), and A4 the bill's PDF.
    const receipt = await printFrom(spage, dpanel, '80 mm');
    const rText = flat(receipt.text);
    const receiptOk = receipt.preset && receipt.receipt && Math.abs(receipt.paperWidth - 302.4) < 1
      && receipt.pageRules.some((p) => /size:\s*80mm\s+\d+mm/.test(p))
      && rText.includes(billD.billNumber) && rText.includes(`To: ${ram.name}`) && rText.includes('TOTAL Rs. 40.00')
      // The quantity with its unit (owner, 22 Nov 2026): 1 of Atta, sold in kg, reads "1 kg", not a bare "1".
      && /\b1 kg\b/.test(rText)
      && /\bPaid\b[^.]*10\.00/.test(rText) && rText.includes('BALANCE DUE Rs. 30.00') && !/Previous balance|TOTAL DUE/.test(rText)
      && rText.includes(flat(terms))
      && !/upi:\/\//i.test(rText) && receipt.images === 0 && receipt.canvases === 0 && receipt.svgs === 0;
    const a4 = await printA4From(spage, dpanel, billD);
    const a4Ok = !a4.preset && a4.status === 200 && a4.type === 'application/pdf' && a4.head === '%PDF-' && a4.size > 1000
      && !!a4.printed && a4.printed.startsWith('blob:') && a4.frames.includes(a4.printed);
    // The receipt as printed, for the eye.
    const paper = await sctx.newPage();
    await paper.setViewportSize({ width: 340, height: 1000 });
    await paper.setContent(receipt.html);
    await shot(paper, 'c15-f-receipt-80mm');
    await paper.close();

    // A walk-in bill: "Walk-in Customer", its balance due (no earlier due), paid today in cash.
    await spage.goto(`${WEB}/bills?bill=${walkIn.id}`);
    const wpanel = await billPanel(spage, walkIn);
    const wDue = flat(await wpanel.getByTestId('bill-due').innerText());
    const wText = flat(await wpanel.innerText());
    const walkInOk = wDue.startsWith('Walk-in Customer') && /Balance due/i.test(wDue) && !/Total due|Earlier due/i.test(wDue)
      && wDue.includes('This bill ₹40') && wDue.includes('− Paid · Cash ₹40') && wText.includes('Paid by Cash today − ₹40.00')
      && !wText.includes('Left on this bill');
    await shot(spage, 'c15-f-card-walk-in');
    await sctx.close();
    const printed = {
      receipt: { preset: receipt.preset, paperWidth: receipt.paperWidth, pageRules: receipt.pageRules, images: receipt.images,
        canvases: receipt.canvases, svgs: receipt.svgs, text: rText.slice(0, 600) },
      a4,
    };
    const billLookOk = settingsOk && cardOk && receiptOk && a4Ok && walkInOk;

    const details = { oldAddress, oldAddressOk, backToCustomers, customersBack, actions, actionsOk,
      cashierButtons, cashierOk, fit, offScreen, payStacked, payFit, phoneOk, settings, settingsOk, card, cardOk, printed, receiptOk, a4Ok,
      walkIn: wDue, walkInOk, bills: { a: billA.billNumber, b: billB.billNumber, c: billC.billNumber, d: billD.billNumber } };
    const correct = oldAddressOk && fromElsewhereOk && actionsOk && cashierOk && phoneOk && billLookOk;
    verdict(ID, correct,
      correct
        ? `${paidOnProbe.takesPaidOn ? 'Payment dated yesterday was stored as yesterday. ' : 'Note: the server ignores paidOn so far (payment dated today); the Date field showed today and sent yesterday. '}/bills/<id> opened bill ${billA.billNumber} in the Bills panel in place of the old address (not on the list's first page; closing kept the history as it was); View bill from Customers and the Dashboard opened the panel with Back returning there; as the Owner, Print opened, the PDF downloaded, a Rs 150 payment from the bill's row saved once, bill by bill on it (Received by the Owner in the bill's history panel), Edit and ⋯ More's Return items opened, a bill was cancelled and another deleted with its reason kept from ⋯ More; the Cashier had Print, WhatsApp and PDF only (no ⋯ More, and no Record Payment on the bill's row); at 390 px nothing was cut off and every action was on screen. Settings flagged a UPI ID that isn't name@bank and sent nothing (the server answers 400 too), then saved the UPI ID and the terms, kept after a reload; bill ${billD.billNumber}'s card showed only its balance due ₹30.00 (this bill ₹40 − paid ₹10 in cash; not the customer's earlier due) and the terms, with no UPI ID and no QR code; Print gave the 80 mm receipt by default (80 mm wide, one page, BALANCE DUE Rs. 30.00 and no previous balance, no image or QR) and A4 printed the bill's PDF from a hidden frame; a walk-in bill showed "Walk-in Customer" and its balance due.`
        : 'A bill did not open or work in the Bills panel as expected, or its card, its print or the bill settings were wrong.',
      details);
  } finally {
    await pdfBrowser?.close();
    await browser.close();
  }
});
