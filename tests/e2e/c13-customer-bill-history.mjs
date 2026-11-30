// C13: a customer's Bill History on the Customers page (29 Oct 2026).
//
// Next to Payment History, each customer row has a Bill History icon. Its panel shows the
// customer, three totals (Bills, Total Billed with cancelled bills left out, Total Due) and the
// customer's bills by month, newest first, every month closed until it's clicked. Each bill shows
// its number, when it was made and by whom, its total and Paid / Due Rs X / Cancelled, and View
// bill opens the full bill in the Bills page's side panel. Opening dues (paper bills) are listed
// above the months (since 25 Nov 2026, owner: Payment History is the payments alone), with no bill
// to open.
//
// Seed: one customer with three bills across two months (Sep 2026: Rs 500 paid in full by the
// owner; Oct 2026: Rs 300 made by the cashier with Rs 100 paid, and Rs 400 cancelled), plus a
// Rs 700 opening due. Correct behaviour asserted:
// - (a) as the Owner: Bills 3 (1 cancelled), Total Billed Rs 800, Total Due Rs 900; the Rs 700
//   opening due listed above the months, with no View bill; October 2026 (2 bills, Rs 300) comes before September 2026
//   (1 bill, Rs 500) and both start closed; October lists the cancelled bill, then the part-paid
//   one (amount, Due Rs 200, made by the cashier); September lists the paid one;
// - (b) View bill opens that bill in the Bills page's panel (/bills?bill=<id>, with "Back to
//   Customers"); the browser's Back returns to Customers, and so does the panel's own Back link;
//   Payment History lists no opening dues;
// - (c) at phone width (390 px) the panel fills the screen with nothing cut off: every row and its
//   View bill button inside the screen, nothing scrolling sideways;
// - (d) a Cashier (CUSTOMERS_VIEW and BILLS_VIEW) sees the same and opens a bill; without BILLS_VIEW
//   (taken out of the profile the page reads: /auth/session's, or /auth/me) there's no Bill
//   History icon; the server refuses an Inventory Manager
//   (no CUSTOMERS_VIEW, 403) and another firm (404).
import crypto from 'node:crypto';
import {
  Api, createCustomer, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, sql, until, verdict, WEB,
} from './lib.mjs';

const ID = 'C13';

/** The status the server answered a GET with. */
async function status(api, url) {
  try {
    await api.get(url);
    return 200;
  } catch (err) {
    return Number(/ -> (\d+):/.exec(err.message)?.[1] ?? 0);
  }
}

/** A staff member of the firm with `role`, signed in through the API too. */
async function staff(f, role, name) {
  const email = `${role.toLowerCase()}-c13-${rand()}@verify.test`;
  const password = 'Stf-' + crypto.randomBytes(5).toString('hex');
  await f.owner.post('/people', { name, email, password, firms: [{ shopId: f.shopId, role }] });
  const api = new Api(f.shopId);
  await api.login(email, password);
  return { name, email, password, api };
}

/** Opens the customer's Bill History from their row; returns the panel once its months are there. */
async function openBillHistory(page, name) {
  await page.getByText(name, { exact: true }).locator('xpath=..').getByRole('button', { name: 'Bill History' })
    .click({ timeout: 20000 });
  const panel = page.locator('.fixed.inset-0').filter({ has: page.getByRole('heading', { name: 'Bill History' }) }).last();
  await panel.getByRole('button', { name: /October 2026/ }).waitFor({ timeout: 15000 });
  await sleep(400); // the panel slides in
  return panel;
}

const rows = (panel) => panel.getByTestId('bill-row');
/** The bill's panel on the Bills page, where View bill opens it. */
const onBill = (bill) => (u) => u.pathname === '/bills' && u.searchParams.get('bill') === String(bill.id);
const billPanel = (page, bill) => page.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
const rowsAre = (panel, n) => until(async () => (await rows(panel).count()) === n, 15000, `${n} bill rows`);

await run(ID, async () => {
  const f = await createFirm('c13');
  const other = await createFirm('c13b');
  const r = rand();
  const cashier = await staff(f, 'CASHIER', `Imran ${r}`);
  const stock = await staff(f, 'INVENTORY_MANAGER', `Suresh ${r}`);
  const product = await createProduct(f.owner, `Atta ${r}`, 100, 100);
  const ram = await createCustomer(f.owner, `Ram Traders ${r}`);
  const items = (quantity) => [{ productId: product.id, quantity }];
  const paid = await f.owner.post('/bills', { customerId: ram.id, items: items(5), paidAmount: 500, paymentMode: 'CASH' });
  const part = await cashier.api.post('/bills', { customerId: ram.id, items: items(3), paidAmount: 100, paymentMode: 'CASH' });
  const cancelled = await f.owner.post('/bills', { customerId: ram.id, items: items(4), paidAmount: 0 });
  await f.owner.patch(`/bills/${cancelled.id}/cancel`);
  // Made in September and October 2026, India time.
  const madeOn = { [paid.id]: '2026-09-15 10:00', [part.id]: '2026-10-05 11:30', [cancelled.id]: '2026-10-20 16:00' };
  for (const [id, at] of Object.entries(madeOn)) sql(`update bills set created_at = '${at}:00+05:30' where id = ${id}`);
  await f.owner.post('/customers/opening-dues', { lines: [{ customerId: ram.id, billDate: null, amount: 700, source: 'TYPED' }] });

  // (d) The server: the cashier may, an Inventory Manager and another firm may not.
  const server = {
    cashier: await status(cashier.api, `/customers/${ram.id}/bills`),
    cashierMonth: await status(cashier.api, `/customers/${ram.id}/bills/2026-10`),
    inventoryManager: await status(stock.api, `/customers/${ram.id}/bills`),
    otherFirm: await status(other.owner, `/customers/${ram.id}/bills`),
    otherFirmMonth: await status(other.owner, `/customers/${ram.id}/bills/2026-10`),
  };
  const serverOk = server.cashier === 200 && server.cashierMonth === 200 && server.inventoryManager === 403
    && server.otherFirm === 404 && server.otherFirmMonth === 404;

  const browser = await launch();
  try {
    // ── (a) As the Owner ──
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/customers`);
    const panel = await openBillHistory(page, ram.name);
    await until(async () => /Total Billed/i.test(await panel.innerText()), 15000, 'totals');
    const text = await panel.innerText();
    const totals = {
      bills: /Bills\s*3\s*\(1 cancelled\)/i.test(text),
      billed: /Total Billed\s*Rs\. 800\.00/i.test(text),
      due: /Total Due\s*Rs\. 900\.00/i.test(text),
      customer: text.includes(ram.name) && text.includes('Indore'),
    };
    const duesCard = panel.getByTestId('opening-dues');
    totals.openingDues = await duesCard.waitFor({ timeout: 15000 }).then(() => true, () => false)
      && (await duesCard.getByTestId('opening-due').count()) === 1 && (await duesCard.innerText()).includes('Rs 700')
      && (await duesCard.getByRole('button', { name: 'View bill' }).count()) === 0;
    const months = (await panel.getByRole('button', { name: /\d+ bills?\b/ }).allInnerTexts()).map((t) => t.replace(/\s+/g, ' ').trim());
    const oct = panel.getByRole('button', { name: /October 2026/ });
    const sep = panel.getByRole('button', { name: /September 2026/ });
    const monthsOk = months.length === 2
      && /^October 2026 · 2 bills Rs\. 300\.00$/.test(months[0]) && /^September 2026 · 1 bill Rs\. 500\.00$/.test(months[1]);
    const closedAtFirst = (await oct.getAttribute('aria-expanded')) === 'false'
      && (await sep.getAttribute('aria-expanded')) === 'false' && (await rows(panel).count()) === 0;
    await shot(page, 'c13-bill-history-closed');

    await oct.click();
    await rowsAre(panel, 2);
    const octRows = await rows(panel).allInnerTexts();
    const septemberStillClosed = (await sep.getAttribute('aria-expanded')) === 'false';
    const octOk = octRows[0].includes(cancelled.billNumber) && octRows[0].includes('Rs. 400.00') && octRows[0].includes('Cancelled')
      && octRows[0].includes('20 Oct 2026')
      && octRows[1].includes(part.billNumber) && octRows[1].includes('Rs. 300.00') && /Due Rs 200\b/.test(octRows[1])
      && octRows[1].includes('05 Oct 2026') && octRows[1].includes('11:30') && octRows[1].includes(`by ${cashier.name}`);
    const cancelledStruck = await rows(panel).first().getByText('Rs. 400.00')
      .evaluate((el) => getComputedStyle(el).textDecorationLine.includes('line-through'));
    await sep.click();
    await rowsAre(panel, 3);
    const sepRow = await rows(panel).nth(2).innerText();
    const sepOk = sepRow.includes(paid.billNumber) && sepRow.includes('Rs. 500.00') && /\bPaid\b/.test(sepRow)
      && /15 Sept? 2026/.test(sepRow) && sepRow.includes('by Owner c13');
    await shot(page, 'c13-bill-history-open');

    // ── (b) View bill, then Back (the browser's, then the panel's own) ──
    await rows(panel).filter({ hasText: part.billNumber }).getByRole('button', { name: 'View bill' }).click();
    await page.waitForURL(onBill(part), { timeout: 15000 });
    await billPanel(page, part).getByRole('heading', { name: part.billNumber }).waitFor({ timeout: 15000 });
    const billPageBack = await billPanel(page, part).getByRole('button', { name: 'Back to Customers' }).count() > 0;
    await shot(page, 'c13-view-bill');
    await page.goBack();
    await page.waitForURL((u) => u.pathname === '/customers', { timeout: 15000 });
    const browserBackOk = await page.getByText(ram.name, { exact: true }).waitFor({ timeout: 15000 }).then(() => true, () => false);

    const again = await openBillHistory(page, ram.name);
    await again.getByRole('button', { name: /September 2026/ }).click();
    await rowsAre(again, 1);
    await rows(again).filter({ hasText: paid.billNumber }).getByRole('button', { name: 'View bill' }).click();
    await page.waitForURL(onBill(paid), { timeout: 15000 });
    await billPanel(page, paid).getByRole('button', { name: 'Back to Customers' }).click();
    await page.waitForURL((u) => u.pathname === '/customers', { timeout: 15000 });
    const pageBackOk = await page.getByText(ram.name, { exact: true }).waitFor({ timeout: 15000 }).then(() => true, () => false);

    // Payment History is the payments alone: no opening dues there.
    await page.getByText(ram.name, { exact: true }).locator('xpath=..').getByRole('button', { name: 'Payment History', exact: true }).click();
    await page.getByRole('heading', { name: 'Payment History' }).waitFor({ timeout: 15000 });
    await sleep(1500);
    const toPayments = (await page.getByTestId('opening-dues').count()) === 0;
    await ctx.close();

    // ── (c) At phone width ──
    const phoneCtx = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const phone = await phoneCtx.newPage();
    await signIn(phone, f.email, f.password);
    await phone.goto(`${WEB}/customers`);
    const phonePanel = await openBillHistory(phone, ram.name);
    await phonePanel.getByRole('button', { name: /October 2026/ }).click();
    await rowsAre(phonePanel, 2);
    await sleep(300);
    const fit = await phonePanel.evaluate((overlay) => {
      const sheet = overlay.lastElementChild;
      const W = window.innerWidth;
      const all = [...sheet.querySelectorAll('*')];
      const name = (el) => `${el.tagName.toLowerCase()} "${(el.innerText || '').trim().slice(0, 30)}"`;
      return {
        width: W,
        sheetWidth: Math.round(sheet.getBoundingClientRect().width),
        outside: all.filter((el) => {
          const b = el.getBoundingClientRect();
          return b.width > 0 && (b.left < -0.5 || b.right > W + 0.5);
        }).map(name),
        cut: all.filter((el) => el.scrollWidth > el.clientWidth + 1 && getComputedStyle(el).overflowX !== 'visible').map(name),
        viewButtons: sheet.querySelectorAll('[data-testid="bill-row"] button').length,
      };
    });
    const phoneOk = fit.sheetWidth === fit.width && fit.outside.length === 0 && fit.cut.length === 0 && fit.viewButtons === 2;
    await shot(phone, 'c13-bill-history-phone');
    await phoneCtx.close();

    // ── (d) As the Cashier ──
    const cctx = await newContext(browser);
    const cpage = await cctx.newPage();
    await signIn(cpage, cashier.email, cashier.password);
    await cpage.goto(`${WEB}/customers`);
    const cPanel = await openBillHistory(cpage, ram.name);
    await until(async () => /Total Billed/i.test(await cPanel.innerText()), 15000, 'cashier totals');
    const cText = await cPanel.innerText();
    const cashierTotals = /Bills\s*3\s*\(1 cancelled\)/i.test(cText) && /Total Billed\s*Rs\. 800\.00/i.test(cText)
      && /Total Due\s*Rs\. 900\.00/i.test(cText);
    await cPanel.getByRole('button', { name: /October 2026/ }).click();
    await rowsAre(cPanel, 2);
    await rows(cPanel).filter({ hasText: part.billNumber }).getByRole('button', { name: 'View bill' }).click();
    await cpage.waitForURL(onBill(part), { timeout: 15000 });
    const cashierOpensBill = await billPanel(cpage, part).getByRole('heading', { name: part.billNumber }).waitFor({ timeout: 15000 })
      .then(() => true, () => false);
    await shot(cpage, 'c13-cashier-bill');

    // As if the Cashier had no BILLS_VIEW: their profile says so, and the icon goes.
    const strip = (v) => (Array.isArray(v) ? v.filter((x) => x !== 'BILLS_VIEW').map(strip)
      : v && typeof v === 'object' ? Object.fromEntries(Object.entries(v).map(([k, x]) => [k, strip(x)])) : v);
    // The page load reads the profile with /auth/session (since 30 Oct 2026), or /auth/me.
    const profileUrl = /\/api\/v1\/auth\/(me|session)(\?|$)/;
    await cpage.route(profileUrl, async (route) => {
      const res = await route.fetch();
      await route.fulfill({ response: res, json: strip(await res.json()) });
    });
    const profile = cpage.waitForResponse((res) => profileUrl.test(res.url()), { timeout: 20000 });
    await cpage.goto(`${WEB}/customers`);
    await profile;
    await cpage.getByText(ram.name, { exact: true }).waitFor({ timeout: 15000 });
    await sleep(800);
    const withoutBillsView = {
      billHistoryIcons: await cpage.getByRole('button', { name: 'Bill History' }).count(),
      paymentHistoryIcons: await cpage.getByRole('button', { name: 'Payment History' }).count(),
    };
    await cctx.close();

    const details = {
      server, totals, months, closedAtFirst, octRows, septemberStillClosed, octOk, cancelledStruck, sepRow, sepOk,
      billPageBack, browserBackOk, pageBackOk, toPayments, fit, phoneOk, cashierTotals, cashierOpensBill, withoutBillsView,
      bills: { paid: paid.billNumber, part: part.billNumber, cancelled: cancelled.billNumber },
    };
    const correct = serverOk && Object.values(totals).every(Boolean) && monthsOk && closedAtFirst && octOk && septemberStillClosed
      && cancelledStruck && sepOk && billPageBack && browserBackOk && pageBackOk && toPayments && phoneOk
      && cashierTotals && cashierOpensBill && withoutBillsView.billHistoryIcons === 0 && withoutBillsView.paymentHistoryIcons > 0;
    verdict(ID, correct,
      correct
        ? 'Bill History showed Bills 3 (1 cancelled), Total Billed Rs 800 and Total Due Rs 900, with the Rs 700 opening due listed above the months and no View bill (Payment History listed none); October and September started closed and listed the right bills, amounts and statuses, newest first; View bill opened each bill in the Bills panel and Back (browser and panel) came back to Customers; at 390 px nothing was cut off; the Cashier saw the same and opened a bill, without BILLS_VIEW there was no icon, and the server refused an Inventory Manager (403) and another firm (404).'
        : 'Bill History did not behave as expected.',
      details);
  } finally {
    await browser.close();
  }
});
