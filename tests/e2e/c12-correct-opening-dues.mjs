// C12: the Owner and a Manager can correct a customer's opening dues (decided 27 Oct 2026).
//
// Opening dues are the paper bills Import Dues brings in (C7), or Add Due adds (C53). One read or
// typed wrong can be edited (date, amount) or deleted from the customer's Bill History panel (Payment
// History until 25 Nov 2026, owner: Payment History is the payments alone), by the Owner and a
// Manager only. Its number is Munim's (OD-…, decided 28 Oct 2026): the Edit dialog shows it with
// the number written on the paper and has no field for it. Correct behaviour asserted, with three
// opening dues on one customer, written on the paper as 112 (Rs 6,000), 140 (Rs 7,000 with
// Rs 1,000 already paid) and 150 (Rs 900 with no date):
// - (a) as a Manager: 112 edited to Rs 5,000 in the Edit dialog, keeping its number; 150 deleted
//   after the confirm dialog; deleting 140 is refused with a plain message (edit its amount
//   instead). The panel's Total Due, the opening dues card and the customer's due on the server
//   all follow (Rs 12,900 → Rs 11,900 → Rs 11,000), and the server's log says the Manager did both
//   (the customer's Changes list was taken off the page, owner 25 Nov 2026: Payment History is the
//   payments alone, with no opening dues and no Changes list);
// - (b) a Cashier sees the same opening dues with no Edit or Delete, and the server refuses them (403).
import crypto from 'node:crypto';
import {
  Api, createCustomer, createFirm, launch, newContext, rand, run, shot, signIn, sleep, until, verdict, WEB,
} from './lib.mjs';

const ID = 'C12';

const daysAgo = (n) => {
  const d = new Date();
  d.setDate(d.getDate() - n);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
};

/** "2026-09-17" → "17 Sep 2026", as the activity log writes a day. */
const day = (iso) => {
  const [y, m, d] = iso.split('-').map(Number);
  return `${d} ${['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'][m - 1]} ${y}`;
};

/** The status the server answered `api` with. */
async function status(api, method, url, body) {
  try {
    await api.req(method, url, body, { okStatuses: [403] });
    return 403;
  } catch (err) {
    return Number(/ -> (\d+):/.exec(err.message)?.[1] ?? 0);
  }
}

/** A staff member of the firm with `role`, signed in through the API too. */
async function staff(f, role, name) {
  const email = `${role.toLowerCase()}-c12-${rand()}@verify.test`;
  const password = 'Stf-' + crypto.randomBytes(5).toString('hex');
  await f.owner.post('/people', { name, email, password, firms: [{ shopId: f.shopId, role }] });
  const api = new Api(f.shopId);
  await api.login(email, password);
  return { name, email, password, api };
}

await run(ID, async () => {
  const f = await createFirm('c12');
  const r = rand();
  const manager = await staff(f, 'MANAGER', `Meena ${r}`);
  const cashier = await staff(f, 'CASHIER', `Imran ${r}`);
  const sharma = await createCustomer(f.owner, `Sharma Kirana ${r}`);
  const d112 = daysAgo(40), d140 = daysAgo(10);
  await f.owner.post('/customers/opening-dues', { lines: [
    { customerId: sharma.id, writtenRef: '112', billDate: d112, amount: 6000, source: 'PHOTO' },
    { customerId: sharma.id, writtenRef: '140', billDate: d140, amount: 7000, source: 'PHOTO' },
    { customerId: sharma.id, writtenRef: '150', billDate: null, amount: 900, source: 'TYPED' },
  ] });
  // Each one's id and Munim number, by the number written on the paper.
  const saved = await f.owner.get(`/customers/${sharma.id}/opening-dues`);
  const ids = Object.fromEntries(saved.map((d) => [d.writtenRef, d.id]));
  const num = Object.fromEntries(saved.map((d) => [d.writtenRef, d.reference]));
  const numbered = Object.values(num).every((n) => /^OD-\d{2}-\d{2}-\d{2}-\d{4}$/.test(n));
  await f.owner.post(`/customers/${sharma.id}/payments`, {
    amount: 1000, paymentMode: 'CASH', allocation: 'BILL_BY_BILL', openingDueId: ids['140'],
  });
  const dueOf = async () => Number((await f.owner.get(`/customers/${sharma.id}`)).totalDue);
  const startDue = await dueOf();

  const browser = await launch();
  try {
    // ── (a) The Manager corrects two of them.
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, manager.email, manager.password);
    await page.goto(`${WEB}/customers`);
    const rowOf = (name) => page.getByText(name, { exact: true }).locator('xpath=..');
    await rowOf(sharma.name).getByRole('button', { name: 'Bill History' }).click({ timeout: 20000 });
    const panel = page.locator('.fixed.inset-0').filter({ hasText: 'Bill History' }).last();
    const card = panel.getByTestId('opening-dues');
    await card.waitFor({ timeout: 15000 });
    // The panel's Total Due (shown in capitals), e.g. "12,900.00"; waits a little for `want`.
    const totalText = async () => (await panel.innerText()).match(/Total Due\s*Rs\. ([\d,.]+)/i)?.[1] ?? null;
    const totalOnceItIs = async (want) => {
      await until(async () => (await totalText()) === want, 15000, `Total Due ${want}`).catch(() => {});
      return totalText();
    };
    const totalBefore = await totalOnceItIs('12,900.00');

    // Edit 112: Rs 6,000 → Rs 5,000. Its number is shown, with no field to change it.
    await card.getByRole('button', { name: `Edit Opening due ${num['112']}` }).click();
    const dialog = page.getByRole('dialog', { name: 'Edit opening due' });
    await dialog.waitFor();
    const editBackdrop = await dialog.evaluate((el) => getComputedStyle(el.parentElement).backdropFilter);
    const numberShown = await dialog.getByTestId('opening-due-number').innerText();
    const editFields = await dialog.locator('input').evaluateAll((els) => els.map((el) => el.getAttribute('aria-label') ?? el.id));
    const noNumberField = (await dialog.getByLabel('Bill no.').count()) === 0 && editFields.length === 2;
    await dialog.getByLabel('Amount').fill('5000');
    await shot(page, 'c12-edit-dialog');
    await dialog.getByRole('button', { name: 'Save' }).click();
    await page.getByText('Opening due saved').first().waitFor({ timeout: 15000 });
    await card.filter({ hasText: 'Rs 5,000' }).waitFor({ timeout: 15000 });
    const totalAfterEdit = await totalOnceItIs('11,900.00');
    const dueAfterEdit = await dueOf();
    const keptNumber = (await f.owner.get(`/customers/${sharma.id}/opening-dues`)).find((d) => d.id === ids['112'])?.reference;

    // Delete 150 (nothing paid on it), after confirming.
    await card.getByRole('button', { name: `Delete Opening due ${num['150']}` }).click();
    const confirmBox = page.getByRole('dialog', { name: 'Delete this opening due?' });
    await confirmBox.waitFor();
    const confirmText = await confirmBox.innerText();
    await sleep(400); // let the dialog fade in
    await shot(page, 'c12-delete-confirm');
    await confirmBox.getByRole('button', { name: 'Delete' }).click();
    await page.getByText('Opening due deleted').first().waitFor({ timeout: 15000 });
    await card.getByRole('button', { name: `Delete Opening due ${num['150']}` }).waitFor({ state: 'detached', timeout: 15000 });
    const totalAfterDelete = await totalOnceItIs('11,000.00');
    const dueAfterDelete = await dueOf();

    // 140 has Rs 1,000 paid on it: deleting it is refused, and it stays.
    await card.getByRole('button', { name: `Delete Opening due ${num['140']}` }).click();
    const refusal = await page.getByText("Can't delete: Rs. 1,000.00 is already paid. Edit the amount instead.")
      .first().innerText({ timeout: 10000 }).catch(() => null);
    const confirmOpened = await page.getByRole('dialog', { name: 'Delete this opening due?' }).count();
    const still140 = await card.getByRole('button', { name: `Delete Opening due ${num['140']}` }).count() === 1;

    const cardText = await card.innerText();
    // Payment History: the payments alone, with no opening dues and no Changes list.
    await page.goto(`${WEB}/customers`);
    await rowOf(sharma.name).getByRole('button', { name: 'Payment History' }).click({ timeout: 20000 });
    const ppanel = page.locator('.fixed.inset-0').filter({ hasText: 'Payment History' }).last();
    await ppanel.getByText(/Last changed by/).first().waitFor({ timeout: 15000 });
    await sleep(1200);
    const noDuesInPayments = (await ppanel.getByTestId('opening-dues').count()) === 0
      && (await ppanel.getByText('Changes', { exact: true }).count()) === 0;
    await shot(page, 'c12-payment-history');
    // The server's log (the customer's history): who did each, and which opening due.
    const logged = (await f.owner.get(`/customers/${sharma.id}/history`)).history ?? [];
    const entry = (action) => logged.find((e) => e.action === action && e.actorName === manager.name);
    const changed = (e, field, from, to) => (e?.changes ?? []).some((c) => c.field === field && c.from === from && c.to === to);
    const edited = entry('OPENING_DUE_EDITED');
    const deleted = entry('OPENING_DUE_DELETED');
    const changesOk = edited?.summary?.startsWith(`No. ${num['112']}, ${day(d112)}`) && changed(edited, 'Amount', 'Rs 6,000', 'Rs 5,000')
      && deleted?.summary?.startsWith(`No. ${num['150']}, no date`)
      && changed(deleted, "Customer's total due", 'Rs 11,900', 'Rs 11,000');
    const listDue = Number((await f.owner.get('/customers?size=100')).content.find((c) => c.id === sharma.id)?.totalDue);
    await ctx.close();

    const managerOk = numbered && startDue === 12900 && totalBefore === '12,900.00'
      && numberShown === `No. ${num['112']} · written as 112` && noNumberField && keptNumber === num['112']
      && dueAfterEdit === 11900 && totalAfterEdit === '11,900.00'
      && dueAfterDelete === 11000 && totalAfterDelete === '11,000.00' && listDue === 11000
      && editBackdrop.includes('blur') && confirmText.includes(`Opening due ${num['150']}`)
      && refusal !== null && confirmOpened === 0 && still140
      && !cardText.includes(`Opening due ${num['150']}`) && cardText.includes(`Opening due ${num['112']}`)
      && cardText.includes('Written as 112') && changesOk && noDuesInPayments;

    // ── (b) The Cashier: the same opening dues, no Edit or Delete.
    const cctx = await newContext(browser);
    const cpage = await cctx.newPage();
    await signIn(cpage, cashier.email, cashier.password);
    await cpage.goto(`${WEB}/customers`);
    await cpage.getByText(sharma.name, { exact: true }).locator('xpath=..')
      .getByRole('button', { name: 'Bill History' }).click({ timeout: 20000 });
    const cpanel = cpage.locator('.fixed.inset-0').filter({ hasText: 'Bill History' }).last();
    const ccard = cpanel.getByTestId('opening-dues');
    await ccard.waitFor({ timeout: 15000 });
    await sleep(800);
    const cashierRows = await ccard.getByTestId('opening-due').count();
    const cashierButtons = await ccard.getByRole('button', { name: /^(Edit|Delete) Opening due/ }).count();
    await shot(cpage, 'c12-cashier-no-buttons');
    await cctx.close();
    const cashierApi = {
      edit: await status(cashier.api, 'PUT', `/customers/${sharma.id}/opening-dues/${ids['112']}`, { billDate: d112, amount: 1 }),
      delete: await status(cashier.api, 'DELETE', `/customers/${sharma.id}/opening-dues/${ids['112']}`),
    };
    const unchanged = (await dueOf()) === 11000;
    const cashierOk = cashierRows === 2 && cashierButtons === 0 && cashierApi.edit === 403 && cashierApi.delete === 403 && unchanged;

    const details = { num, numbered, numberShown, editFields, noNumberField, keptNumber,
      startDue, totalBefore, totalAfterEdit, dueAfterEdit, totalAfterDelete, dueAfterDelete, listDue, editBackdrop,
      confirmText, refusal, confirmOpened, still140, changesOk, noDuesInPayments, cardText, cashierRows, cashierButtons, cashierApi, unchanged };
    const correct = managerOk && cashierOk;
    verdict(ID, correct,
      correct
        ? 'The Manager edited opening due 112 (Munim number shown, no field for it, unchanged) to Rs 5,000 and deleted 150 from Bill History; deleting the part-paid 140 was refused with a plain message; Total Due and the server followed (Rs 12,900 → 11,900 → 11,000), and the server log names the Manager for both; Payment History shows no opening dues and no Changes list. The Cashier saw the opening dues with no Edit or Delete, and the server refused both (403).'
        : 'Correcting opening dues did not behave as expected.',
      details);
  } finally {
    await browser.close();
  }
});
