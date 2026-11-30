// C53 (25 Nov 2026): Add Due on the Customers page (owner): an icon in a customer's Actions, after Record
// Payment, opens a small window to add one due they owed from before Munim. Asserted:
//   1. The row's Actions are Record Payment, Add Due, Payment History, Bill History, Edit Customer, in that
//      order, and all five fit in the Actions column.
//   2. Add Due opens "Add Due" for that customer: Date is today, Add Due is off until an amount is typed,
//      a later day is flagged, and the preview says the due goes from Rs. 0.00 to Rs. 5,000.00.
//   3. Rs 5,000 dated 40 days ago with bill no. 1187 saves (201): the toast names it, the window closes, the
//      row's due is Rs 5,000 without a reload, the server has one TYPED opening due (OD- number, 1187) and
//      the customer owes 5,000; Bill History lists it with its number and no View bill, Payment History doesn't.
//   4. The same bill no. again is refused with the server's message, the window stays open, nothing added.
//   5. At phone width (390 px) the window fits the screen, Amount and Date stacked.
import { createCustomer, createFirm, launch, newContext, run, shot, signIn, sleep, sql, until, verdict, WEB } from './lib.mjs';

const ID = 'C53';
const indiaDay = (offset) => new Date(Date.now() + offset * 86400000).toLocaleDateString('en-CA', { timeZone: 'Asia/Kolkata' });
const today = indiaDay(0);
const fortyDaysAgo = indiaDay(-40);
const ACTIONS = ['Record Payment', 'Add Due', 'Payment History', 'Bill History', 'Edit Customer'];

await run(ID, async () => {
  const f = await createFirm('c53');
  const name = `Sharma C53 ${Date.now() % 100000}`;
  const c = await createCustomer(f.owner, name);

  const browser = await launch();
  const problems = [];
  const seen = {};
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/customers`);
    const row = page.getByText(name, { exact: true }).locator('xpath=..');
    await row.waitFor({ timeout: 20000 });

    // 1.
    const actions = row.locator('button[aria-label]');
    seen.actions = await actions.evaluateAll((els) => els.map((e) => e.getAttribute('aria-label')));
    if (JSON.stringify(seen.actions) !== JSON.stringify(ACTIONS)) problems.push(`the row's actions are ${seen.actions.join(', ')}`);
    seen.fit = await row.evaluate((el) => {
      const cell = el.lastElementChild.getBoundingClientRect();
      return [...el.lastElementChild.querySelectorAll('button')].every((b) => {
        const r = b.getBoundingClientRect();
        return r.left >= cell.left - 0.5 && r.right <= cell.right + 0.5;
      });
    });
    if (!seen.fit) problems.push("the five icons don't fit in the Actions column");

    // 2.
    await row.getByRole('button', { name: 'Add Due', exact: true }).click();
    const dialog = page.getByRole('dialog').filter({ has: page.getByRole('heading', { name: 'Add Due' }) });
    await dialog.waitFor({ timeout: 10000 });
    const amount = dialog.locator('#add-due-amount');
    const date = dialog.locator('#add-due-date');
    const save = dialog.getByRole('button', { name: 'Add Due', exact: true });
    seen.opened = {
      customer: (await dialog.innerText()).includes(name),
      date: await date.inputValue(),
      saveOff: !(await save.isEnabled()),
    };
    if (!seen.opened.customer || seen.opened.date !== today || !seen.opened.saveOff) problems.push(`the window opened as ${JSON.stringify(seen.opened)}`);
    await amount.fill('5000');
    await date.fill(indiaDay(2));
    seen.future = { flagged: await dialog.getByText("The date can't be later than today.").isVisible(), saveOff: !(await save.isEnabled()) };
    if (!seen.future.flagged || !seen.future.saveOff) problems.push(`a later day: ${JSON.stringify(seen.future)}`);
    await date.fill(fortyDaysAgo);
    await dialog.locator('#add-due-ref').fill('1187');
    seen.preview = (await dialog.getByTestId('add-due-preview').innerText()).replace(/\s+/g, ' ').trim();
    if (!seen.preview.startsWith('Due goes from Rs. 0.00 to Rs. 5,000.00.')) problems.push(`the preview says "${seen.preview}"`);
    await shot(page, 'c53-add-due');

    // 3.
    const [res] = await Promise.all([
      page.waitForResponse((x) => new URL(x.url()).pathname === `/api/v1/customers/${c.id}/opening-dues` && x.request().method() === 'POST', { timeout: 15000 }),
      save.click(),
    ]);
    seen.status = res.status();
    seen.sent = res.request().postDataJSON();
    if (seen.status !== 201) problems.push(`Add Due answered ${seen.status}`);
    if (JSON.stringify(seen.sent) !== JSON.stringify({ amount: 5000, billDate: fortyDaysAgo, writtenRef: '1187' })) problems.push(`sent ${JSON.stringify(seen.sent)}`);
    await dialog.waitFor({ state: 'detached', timeout: 5000 }).catch(() => problems.push("the window didn't close"));
    seen.toast = await page.getByText(/Rs\. 5,000\.00 due added for/).first().innerText().catch(() => null);
    if (!seen.toast || !seen.toast.includes(name) || !/\(OD-/.test(seen.toast)) problems.push(`the toast: ${seen.toast}`);
    await until(async () => /5,000/.test(await row.innerText()), 5000, 'the row shows 5,000').catch(() => {});
    seen.rowText = (await row.innerText()).replace(/\s+/g, ' ');
    if (!/5,000/.test(seen.rowText)) problems.push(`the row doesn't show the new due: ${seen.rowText}`);
    seen.saved = sql(`select count(*) || '|' || min(written_ref) || '|' || min(bill_date)::text || '|' || min(source) || '|' || min(reference) from customer_opening_dues where customer_id=${c.id}`);
    seen.due = sql(`select total_due::numeric(12,0) from customers where id=${c.id}`);
    const [count, ref, day, source, number] = seen.saved.split('|');
    if (count !== '1' || ref !== '1187' || day !== fortyDaysAgo || source !== 'TYPED' || !number.startsWith('OD-')) problems.push(`saved: ${seen.saved}`);
    if (seen.due !== '5000') problems.push(`the customer owes ${seen.due}, not 5000`);
    await row.getByRole('button', { name: 'Bill History', exact: true }).click();
    const dues = page.getByTestId('opening-dues');
    await until(async () => (await dues.getByText(number).count()) > 0, 10000, 'Bill History lists it').catch(() => problems.push(`Bill History doesn't list ${number}`));
    seen.billHistory = { viewBill: await dues.getByRole('button', { name: 'View bill' }).count(), text: (await dues.innerText().catch(() => '')).replace(/\s+/g, ' ') };
    if (seen.billHistory.viewBill !== 0 || !seen.billHistory.text.includes('Written as 1187')) problems.push(`Bill History's opening due: ${JSON.stringify(seen.billHistory)}`);
    await shot(page, 'c53-bill-history');
    await page.goto(`${WEB}/customers`);
    await row.getByRole('button', { name: 'Payment History', exact: true }).click({ timeout: 20000 });
    await page.getByRole('heading', { name: 'Payment History' }).waitFor({ timeout: 10000 });
    await sleep(1500);
    seen.duesInPayments = await page.getByTestId('opening-dues').count();
    if (seen.duesInPayments !== 0) problems.push('Payment History still lists opening dues');
    await page.goto(`${WEB}/customers`);
    await row.waitFor({ timeout: 20000 });

    // 4.
    await row.getByRole('button', { name: 'Add Due', exact: true }).click();
    await dialog.waitFor({ timeout: 10000 });
    await amount.fill('5000');
    await date.fill(fortyDaysAgo);
    await dialog.locator('#add-due-ref').fill('1187');
    const [again] = await Promise.all([
      page.waitForResponse((x) => new URL(x.url()).pathname === `/api/v1/customers/${c.id}/opening-dues` && x.request().method() === 'POST', { timeout: 15000 }),
      save.click(),
    ]);
    seen.againStatus = again.status();
    seen.againToast = await page.getByText(/already added for/).first().innerText({ timeout: 5000 }).catch(() => null);
    seen.stillOpen = await dialog.isVisible();
    if (seen.againStatus !== 400 || !seen.againToast?.includes(number) || !seen.stillOpen) {
      problems.push(`the same bill again: ${seen.againStatus}, "${seen.againToast}", open ${seen.stillOpen}`);
    }
    if (sql(`select count(*) from customer_opening_dues where customer_id=${c.id}`) !== '1') problems.push('the same bill was added twice');
    await dialog.getByRole('button', { name: 'Cancel' }).click();

    // 5.
    const phone = await newContext(browser, { viewport: { width: 390, height: 844 } });
    const p2 = await phone.newPage();
    await signIn(p2, f.email, f.password);
    await p2.goto(`${WEB}/customers`);
    const row2 = p2.getByText(name, { exact: true }).locator('xpath=..');
    await row2.waitFor({ timeout: 20000 });
    await row2.getByRole('button', { name: 'Add Due', exact: true }).click();
    const d2 = p2.getByRole('dialog').filter({ has: p2.getByRole('heading', { name: 'Add Due' }) });
    await d2.waitFor({ timeout: 10000 });
    await sleep(300);
    seen.phone = await d2.evaluate((overlay) => {
      const box = (el) => el.getBoundingClientRect();
      const a = box(overlay.querySelector('#add-due-amount')), d = box(overlay.querySelector('#add-due-date'));
      const outside = [...overlay.querySelectorAll('input,button')].filter((el) => { const r = box(el); return r.left < 0 || r.right > window.innerWidth + 0.5; }).length;
      return { stacked: d.top >= a.bottom, sameWidth: Math.abs(a.width - d.width) < 1, outside };
    });
    if (!seen.phone.stacked || !seen.phone.sameWidth || seen.phone.outside) problems.push(`at phone width: ${JSON.stringify(seen.phone)}`);
    await shot(p2, 'c53-phone');
  } finally {
    await browser.close();
  }

  verdict(ID, problems.length === 0, problems.length === 0
    ? `The row's actions were ${ACTIONS.join(', ')}, all inside the column. Add Due opened for the customer with today's date and Add Due off; a later day was flagged; the preview said Rs. 0.00 to Rs. 5,000.00. Rs 5,000 dated ${fortyDaysAgo} with bill no. 1187 saved (201), the toast named its OD number, the row showed 5,000 without a reload, the server had one TYPED opening due and a due of 5,000, and Bill History listed it (written as 1187, no View bill) while Payment History listed no opening dues. The same bill no. again was refused with the number of the one there, the window stayed open and nothing was added. At 390 px Amount and Date were stacked at one width, nothing outside the screen.`
    : problems.join('; '), seen);
});
