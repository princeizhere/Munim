// CR-A6-1 (Codex review, 4 Nov 2026): two Record Payment dialogs open for the same customer in two
// tabs, each saving a Rs 4,000 lump sum before either reply is back, sent the same retry id (it was
// kept in the browser's shared storage under the firm and the body), so the server took the second
// for a retry of the first: both said "recorded" but only one payment was kept.
//
// Correct behaviour asserted: two payments, two different ids; the due goes 10,000 -> 2,000.
import {
  WEB, createFirm, createProduct, createCustomer, launch, newContext, signIn, shot, verdict, run, sleep, sql,
} from './lib.mjs';

const ID = 'CR-A6-1';

await run(ID, async () => {
  const f = await createFirm('cra61');
  const item = await createProduct(f.owner, 'Mustard Oil 15L', 2500, 100);
  const cust = await createCustomer(f.owner, 'CRA61 Two Tab Customer');
  await f.owner.post('/bills', { customerId: cust.id, items: [{ productId: item.id, quantity: 4 }], paidAmount: 0 });

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const path = `/api/v1/customers/${cust.id}/payments`;
    // Hold each payment until both tabs have sent theirs: "before either response".
    const held = [];
    const ids = [];
    let release;
    const bothSent = new Promise((r) => { release = r; });
    await ctx.route((url) => new URL(url).pathname === path, async (route) => {
      if (route.request().method() !== 'POST') return route.continue();
      ids.push(route.request().postDataJSON().clientRequestId);
      held.push(route);
      if (held.length === 2) release();
      await Promise.race([bothSent, sleep(8000)]);
      await route.continue();
    });

    const page1 = await ctx.newPage();
    await signIn(page1, f.email, f.password);
    const page2 = await ctx.newPage();
    const open = async (page) => {
      await page.goto(WEB + '/customers');
      const row = page.getByText('CRA61 Two Tab Customer', { exact: true }).locator('xpath=..');
      await row.getByRole('button', { name: 'Record Payment' }).click();
      const dialog = page.getByRole('dialog');
      await dialog.getByPlaceholder('Enter amount').fill('4000');
      return dialog;
    };
    const d1 = await open(page1);
    const d2 = await open(page2);
    await d1.getByRole('button', { name: 'Record Payment' }).click();
    await sleep(300);
    await d2.getByRole('button', { name: 'Record Payment' }).click();
    await sleep(3000);
    await shot(page2, 'cr-a6-1-two-tab-payments');

    const after = await f.owner.get(`/customers/${cust.id}`);
    const rows = Number(sql(`select count(*) from customer_payments where customer_id=${cust.id}`));
    const ok = Number(after.totalDue) === 2000 && rows === 2 && ids.length === 2 && ids[0] !== ids[1];
    verdict(ID, ok,
      ok ? 'Two tabs recorded two Rs 4,000 payments with two ids (due 2,000).'
        : `Two tabs sent ${ids.length} POSTs (ids ${ids[0] === ids[1] ? 'the same' : 'different'}), ${rows} payment rows, due 10,000 -> ${after.totalDue}`,
      { ids, rows, dueAfter: after.totalDue, expectedDue: 2000 });
  } finally {
    await browser.close();
  }
});
