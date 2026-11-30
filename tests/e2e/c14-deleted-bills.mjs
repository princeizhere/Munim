// C14: Deleted Bills on the Bills page (29 Oct 2026).
//
// Owner's request: "On the Bills page add one button, Deleted Bills. When we click on it we can see
// the deleted bills, and it will show all of the information for the deleted bill there." The button
// is for those who may delete bills (Owner and Manager). It opens a side panel over the blurred page:
// the firm's deleted bills, newest first, 10 a page with the tables' pager (30 Oct 2026), found by bill
// number or customer, each with "Deleted by <name> · <when>", "Made by <name>" and a Deleted chip.
// Opening one shows the whole bill as it was, read-only, with no actions.
//
// Seed: a Manager and a Cashier; 21 walk-in bills made and deleted by the owner (so there are more
// than one page); then the Manager's bill for Ram Traders: 2.5 kg Atta at Rs 40 and 3 Maggi at Rs 12
// (Rs 136), Rs 50 paid in cash; and a bill the owner keeps. Correct behaviour asserted:
// - (a) the Manager deletes the bill on the Bills page, giving a reason in the delete dialog. The
//   reason is required (30 Oct 2026): the box is marked required, Delete Bill stays off while it's
//   empty, blank or under 3 characters, and comes on once it's filled; the server refuses a delete
//   with no reason or a too-short one (400, "Say why this bill is being deleted") and keeps the bill;
// - (b) as the Owner, Deleted Bills opens a panel (the page behind blurred) listing 20 bills, the
//   Manager's first, with its number, customer, Rs. 136.00, "Deleted by <manager> · <when>", "Made by
//   <manager>" and Deleted; 10 a page from the server with the pager (Next: 10 more, then the last 2,
//   22 in all; each page asked for 10 at a time); a search finds it by customer and by bill number, the kept bill isn't there, and a
//   stranger's name shows "No deleted bills match.";
// - (c) opening it shows the bill read-only: Deleted badge, Made by and Deleted by the Manager, the
//   reason, the customer, both items (2.5 kg × Rs. 40.00 = Rs. 100.00, 3 PC × Rs. 12.00 = Rs. 36.00),
//   Total Rs. 136.00, Paid Rs. 50.00, Due Rs. 86.00, the payment (Rs. 50.00 via Cash, Received by the
//   Manager) and the History (made the bill … deleted the bill, with the reason); no Edit, Pay,
//   Print, WhatsApp, Return, Restore or Delete anywhere in the panel; Back returns to the list;
// - (d) at phone width (390 px) the button is on screen, the panel fills the screen, and the list and
//   the opened bill have nothing cut off or outside it;
// - (e) a Cashier has no Deleted Bills button, and the server refuses them (403) the list and the bill.
import crypto from 'node:crypto';
import {
  Api, createCustomer, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, until, verdict, WEB,
} from './lib.mjs';

const ID = 'C14';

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
  const email = `${role.toLowerCase()}-c14-${rand()}@verify.test`;
  const password = 'Stf-' + crypto.randomBytes(5).toString('hex');
  await f.owner.post('/people', { name, email, password, firms: [{ shopId: f.shopId, role }] });
  const api = new Api(f.shopId);
  await api.login(email, password);
  return { name, email, password, api };
}

/** Opens Deleted Bills from the Bills page; returns the panel once its first rows are there. */
async function openDeletedBills(page) {
  await page.getByRole('button', { name: 'Deleted Bills' }).click({ timeout: 20000 });
  const panel = page.locator('.fixed.inset-0').filter({ has: page.getByRole('heading', { name: 'Deleted Bills' }) }).last();
  await panel.getByTestId('deleted-bill-row').first().waitFor({ timeout: 15000 });
  await sleep(400); // the panel slides in
  return panel;
}

const rows = (panel) => panel.getByTestId('deleted-bill-row');
const rowsAre = (panel, n) => until(async () => (await rows(panel).count()) === n, 15000, `${n} deleted bill rows`);
const flat = (s) => s.replace(/\s+/g, ' ').trim();

/** Whether anything in the panel's sheet sticks out of the screen or is cut off sideways. */
const fitCheck = (overlay) => {
  const sheet = overlay.lastElementChild;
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
    cut: all.filter((el) => el.scrollWidth > el.clientWidth + 1 && getComputedStyle(el).overflowX !== 'visible').map(name),
  };
};

await run(ID, async () => {
  const f = await createFirm('c14');
  const r = rand();
  const manager = await staff(f, 'MANAGER', `Ravi ${r}`);
  const cashier = await staff(f, 'CASHIER', `Imran ${r}`);
  const atta = await createProduct(f.owner, `Atta ${r}`, 40, 100, { unit: 'kg' });
  const maggi = await createProduct(f.owner, `Maggi ${r}`, 12, 100);
  const ram = await createCustomer(f.owner, `Ram Traders ${r}`);

  // 21 older deleted bills: walk-in, paid in full, deleted by the owner (saying why: required).
  for (let i = 0; i < 21; i++) {
    const b = await f.owner.post('/bills', { items: [{ productId: maggi.id, quantity: 1 }], paidAmount: 12, paymentMode: 'CASH' });
    await f.owner.req('DELETE', `/bills/${b.id}`, { reason: 'Test bill' });
  }
  // The Manager's bill: 2.5 kg Atta (Rs 100) and 3 Maggi (Rs 36), Rs 50 paid in cash, Rs 86 due.
  const bill = await manager.api.post('/bills', {
    customerId: ram.id,
    items: [{ productId: atta.id, quantity: 2.5 }, { productId: maggi.id, quantity: 3 }],
    paidAmount: 50,
    paymentMode: 'CASH',
  });
  const kept = await f.owner.post('/bills', { customerId: ram.id, items: [{ productId: maggi.id, quantity: 2 }], paidAmount: 0 });
  const reason = `Customer returned everything ${r}`;

  // (e) The server refuses the Cashier.
  const cashierList = await status(cashier.api, '/bills/deleted');
  // (a) The server refuses a delete with no reason, or one under 3 characters, and keeps the bill.
  const noReason = {
    none: await f.owner.req('DELETE', `/bills/${kept.id}`, undefined, { okStatuses: [400] }),
    empty: await f.owner.req('DELETE', `/bills/${kept.id}`, {}, { okStatuses: [400] }),
    short: await f.owner.req('DELETE', `/bills/${kept.id}`, { reason: '  ab ' }, { okStatuses: [400] }),
  };
  const serverRefuses = Object.values(noReason).every((b) => b?.error === 'Say why this bill is being deleted')
    && (await f.owner.get(`/bills/${kept.id}`)).id === kept.id;

  const browser = await launch();
  try {
    // ── (a) The Manager deletes it on the Bills page, with a reason ──
    const mctx = await newContext(browser);
    const mpage = await mctx.newPage();
    await signIn(mpage, manager.email, manager.password);
    await mpage.goto(`${WEB}/bills`);
    const billRow = mpage.locator('div', { hasText: `#${bill.billNumber}` })
      .filter({ has: mpage.getByRole('button', { name: 'Delete Bill' }) }).last();
    await billRow.getByRole('button', { name: 'Delete Bill' }).click({ timeout: 20000 });
    const dialog = mpage.getByRole('dialog', { name: 'Delete this bill?' });
    const reasonBox = dialog.getByLabel('Reason for deleting');
    const deleteButton = dialog.getByRole('button', { name: 'Delete Bill' });
    // Required: marked so, and Delete Bill is off until it has 3 characters.
    const offWhile = {};
    for (const [what, text] of [['empty', ''], ['blank', '    '], ['two letters', 'ab']]) {
      await reasonBox.fill(text);
      offWhile[what] = await deleteButton.isDisabled();
    }
    const reasonRequired = {
      required: await reasonBox.evaluate((el) => el.required && el.getAttribute('aria-required') === 'true'),
      marked: /Reason for deleting\s*\*/.test(await dialog.innerText()),
      tooShortSaid: await dialog.getByText('At least 3 characters.').isVisible(),
      ...offWhile,
    };
    await shot(mpage, 'c14-delete-reason-required');
    await reasonBox.fill(reason);
    reasonRequired.onWhenFilled = await deleteButton.isEnabled();
    await shot(mpage, 'c14-delete-with-reason');
    await deleteButton.click();
    await mpage.getByText(`Bill ${bill.billNumber} deleted`).waitFor({ timeout: 15000 });
    const managerHasButton = await mpage.getByRole('button', { name: 'Deleted Bills' }).count() === 1;
    await mctx.close();
    const deletedEntry = (await f.owner.get(`/bills/deleted?q=${encodeURIComponent(bill.billNumber)}`)).content[0];
    const cashierOne = await status(cashier.api, `/bills/deleted/${deletedEntry.id}`);

    // ── (b) The Owner: Deleted Bills ──
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    const asked = [];
    page.on('request', (req) => {
      const u = new URL(req.url());
      if (u.pathname.endsWith('/api/v1/bills/deleted')) asked.push({ page: u.searchParams.get('page'), size: u.searchParams.get('size') });
    });
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/bills`);
    const panel = await openDeletedBills(page);
    await rowsAre(panel, 10);
    const firstRow = flat(await rows(panel).first().innerText());
    const rowOk = firstRow.includes(`#${bill.billNumber}`) && firstRow.includes(ram.name) && firstRow.includes('Rs. 136.00')
      && /\bDeleted\b/i.test(firstRow) && firstRow.includes(`Deleted by ${manager.name} · `) && /\d{2}:\d{2}/.test(firstRow)
      && firstRow.includes(`Made by ${manager.name}`);
    // The page behind is blurred.
    const blurred = await panel.evaluate((overlay) => getComputedStyle(overlay.firstElementChild).backdropFilter.includes('blur'));
    await shot(page, 'c14-deleted-bills-list');

    // The pager: 10 a page from the server; Next brings 10 more, then the last 2.
    const next = panel.getByRole('button', { name: 'Next' });
    const prevOff = await panel.getByRole('button', { name: 'Previous' }).isDisabled();
    await next.click();
    await until(async () => asked.some((a) => a.page === '1'), 15000, 'page 2 asked');
    await rowsAre(panel, 10);
    await next.click();
    await rowsAre(panel, 2);
    const lastPage = await next.isDisabled();
    await shot(page, 'c14-deleted-bills-pager');
    await panel.getByRole('button', { name: 'Previous' }).click();
    await panel.getByRole('button', { name: 'Previous' }).click();
    await rowsAre(panel, 10);
    const pagesAsked = asked.map((a) => `${a.page}/${a.size}`);
    const paged = prevOff && lastPage && pagesAsked[0] === '0/10' && pagesAsked.includes('1/10') && pagesAsked.includes('2/10')
      && asked.every((a) => a.size === '10');

    // Search: by customer, by number; the kept bill isn't there; a stranger finds nothing.
    const search = panel.getByLabel('Search deleted bills');
    await search.fill(ram.name.toUpperCase());
    await rowsAre(panel, 1);
    const byCustomer = (await rows(panel).first().innerText()).includes(bill.billNumber);
    await search.fill(bill.billNumber);
    await rowsAre(panel, 1);
    const byNumber = (await rows(panel).first().innerText()).includes(ram.name);
    await search.fill(kept.billNumber);
    await panel.getByText('No deleted bills match.').waitFor({ timeout: 15000 });
    const keptAbsent = (await rows(panel).count()) === 0;
    await search.fill(`Nobody ${r}`);
    await panel.getByText('No deleted bills match.').waitFor({ timeout: 15000 });
    await search.fill('');
    await rowsAre(panel, 10);

    // ── (c) Opening it ──
    await rows(panel).first().click();
    const card = panel.getByTestId('deleted-bill');
    await card.waitFor({ timeout: 15000 });
    await card.getByText('History', { exact: true }).waitFor({ timeout: 15000 });
    await sleep(300);
    const text = flat(await card.innerText());
    const items = (await card.getByTestId('deleted-bill-item').allInnerTexts()).map(flat);
    const payments = (await card.getByTestId('deleted-bill-payment').allInnerTexts()).map(flat);
    const history = text.slice(text.indexOf('History'));
    const detail = {
      badge: /\bDeleted\b/i.test(text.slice(0, 60)) && text.startsWith(bill.billNumber),
      madeBy: text.includes(`Made by ${manager.name}`),
      deletedBy: new RegExp(`Deleted by ${manager.name} · \\d{2} \\w{3} \\d{4}, \\d{2}:\\d{2}`).test(text),
      reason: text.includes(`Reason: ${reason}`),
      customer: text.includes(`Customer: ${ram.name}`),
      items: items.length === 2
        && items[0].includes(atta.name) && items[0].includes('2.5 kg × Rs. 40.00') && items[0].includes('Rs. 100.00')
        && items[1].includes(maggi.name) && items[1].includes('3 PC × Rs. 12.00') && items[1].includes('Rs. 36.00'),
      totals: /Subtotal\s*Rs\. 136\.00/.test(text) && /(?<!Sub)Total\s*Rs\. 136\.00/.test(text)
        && /Paid\s*Rs\. 50\.00/.test(text) && /Due\s*Rs\. 86\.00/.test(text),
      payment: payments.length === 1 && payments[0].includes('Rs. 50.00 via Cash') && payments[0].includes(`Received by ${manager.name}`),
      // Each entry: the name on its own line, then the role and what they did (HistoryList).
      history: history.includes(`${manager.name} Manager made the bill`)
        && history.includes(`${manager.name} Manager deleted the bill · ${reason}`)
        && history.indexOf('made the bill') < history.indexOf('deleted the bill'),
    };
    const buttons = (await panel.getByRole('button').allInnerTexts()).map(flat).filter(Boolean);
    const actions = await panel.getByRole('button', { name: /Edit|Pay|Print|WhatsApp|Return|Restore|Delete Bill|PDF|Cancel/ }).count();
    const readOnly = actions === 0 && (await card.getByRole('button').count()) === 0;
    await shot(page, 'c14-deleted-bill-open');
    // The rest of it: payments and history.
    await card.evaluate((el) => el.parentElement.scrollTo(0, el.parentElement.scrollHeight));
    await sleep(200);
    await shot(page, 'c14-deleted-bill-open-end');
    await panel.getByRole('button', { name: 'Deleted Bills' }).click();
    await rowsAre(panel, 10);
    const backOk = (await panel.getByTestId('deleted-bill').count()) === 0;
    await ctx.close();

    // ── (d) At phone width ──
    const phoneCtx = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const phone = await phoneCtx.newPage();
    await signIn(phone, f.email, f.password);
    await phone.goto(`${WEB}/bills`);
    const phoneButton = phone.getByRole('button', { name: 'Deleted Bills' });
    await phoneButton.waitFor({ timeout: 20000 });
    const buttonBox = await phoneButton.boundingBox();
    const buttonOnScreen = !!buttonBox && buttonBox.x >= 0 && buttonBox.x + buttonBox.width <= 390;
    await shot(phone, 'c14-phone-toolbar');
    const phonePanel = await openDeletedBills(phone);
    const phoneList = await phonePanel.evaluate(fitCheck);
    await shot(phone, 'c14-phone-list');
    await rows(phonePanel).first().click();
    await phonePanel.getByTestId('deleted-bill').getByText('History', { exact: true }).waitFor({ timeout: 15000 });
    await sleep(300);
    const phoneBill = await phonePanel.evaluate(fitCheck);
    await shot(phone, 'c14-phone-bill');
    const phoneOk = buttonOnScreen
      && phoneList.sheetWidth === phoneList.width && phoneList.outside.length === 0 && phoneList.cut.length === 0
      && phoneBill.sheetWidth === phoneBill.width && phoneBill.outside.length === 0 && phoneBill.cut.length === 0;
    await phoneCtx.close();

    // ── (e) The Cashier ──
    const cctx = await newContext(browser);
    const cpage = await cctx.newPage();
    await signIn(cpage, cashier.email, cashier.password);
    await cpage.goto(`${WEB}/bills`);
    await cpage.getByRole('button', { name: 'Export to CSV' }).waitFor({ timeout: 20000 });
    await sleep(500);
    const cashierButtons = await cpage.getByRole('button', { name: 'Deleted Bills' }).count();
    await shot(cpage, 'c14-cashier-bills');
    await cctx.close();

    const details = {
      bill: bill.billNumber, kept: kept.billNumber, reasonRequired, noReason, serverRefuses,
      managerHasButton, firstRow, rowOk, blurred, pagesAsked, paged,
      byCustomer, byNumber, keptAbsent, detail, items, payments, buttons, readOnly, backOk,
      phone: { buttonBox, phoneList, phoneBill, phoneOk }, cashier: { buttons: cashierButtons, list: cashierList, one: cashierOne },
    };
    const correct = Object.values(reasonRequired).every(Boolean) && serverRefuses
      && managerHasButton && rowOk && blurred && paged && byCustomer && byNumber && keptAbsent
      && Object.values(detail).every(Boolean) && readOnly && backOk && phoneOk
      && cashierButtons === 0 && cashierList === 403 && cashierOne === 403;
    verdict(ID, correct,
      correct
        ? `The reason box was required (Delete Bill off while empty, blank or 2 letters, on once filled) and the server refused a delete with none or a short one (400, bill kept); the Manager deleted ${bill.billNumber} with a reason; as the Owner, Deleted Bills listed it first (number, customer, Rs. 136.00, Deleted by the Manager with the time, Made by, Deleted chip) over the blurred page, 10 a page with the pager (Next: 10, then the last 2; asked 10 at a time), found by customer and number (the kept bill not there); opened read-only it showed both items with units and line totals, Total 136, Paid 50, Due 86, the cash payment received by the Manager, the reason and the history, with no actions; at 390 px nothing was cut off; the Cashier had no button and got 403.`
        : 'Deleted Bills did not behave as expected.',
      details);
  } finally {
    await browser.close();
  }
});
