// B5-6: double-clicking Record Payment (Customers page) or Pay (the bill's panel on the Bills
// page, which replaced the bill page on 29 Oct 2026) creates two payments: the button stays
// enabled while the request runs. Since 2 Nov 2026 the bill's panel has no Pay: a bill's payment is
// recorded from its row on the Bills page (the Record Payment icon), in the Customers page's window,
// started bill by bill on that bill; that one is double-clicked instead.
//
// Correct behaviour asserted: a double-click of Rs 4,000 records ONE payment; the due goes
// 10,000 -> 6,000 (checked through the API and the database).
import {
  WEB, createFirm, createProduct, createCustomer, launch, newContext, signIn, shot, verdict, run, sleep, sql,
} from './lib.mjs';

const ID = 'B5-6';

await run(ID, async () => {
  const f = await createFirm('b56');
  const item = await createProduct(f.owner, 'Mustard Oil 15L', 2500, 100);
  const custA = await createCustomer(f.owner, 'B56 Khata Customer');
  const custB = await createCustomer(f.owner, 'B56 Bill Customer');
  // Each owes Rs 10,000 from one credit bill.
  await f.owner.post('/bills', { customerId: custA.id, items: [{ productId: item.id, quantity: 4 }], paidAmount: 0 });
  const billB = await f.owner.post('/bills', { customerId: custB.id, items: [{ productId: item.id, quantity: 4 }], paidAmount: 0 });

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    const posts = [];
    page.on('request', (r) => {
      if (r.method() === 'POST' && /\/api\/v1\/(customers|bills)\/\d+\/payments$/.test(new URL(r.url()).pathname)) {
        posts.push({ path: new URL(r.url()).pathname, body: r.postDataJSON(), at: Date.now() });
      }
    });
    await signIn(page, f.email, f.password);

    // ── Customers page: Record Payment Rs 4,000, double-clicked ──────────────
    await page.goto(WEB + '/customers');
    const row = page.getByText('B56 Khata Customer', { exact: true }).locator('xpath=..');
    await row.getByRole('button', { name: 'Record Payment' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByPlaceholder('Enter amount').fill('4000');
    await dialog.getByRole('button', { name: 'Record Payment' }).dblclick();
    await sleep(1500);
    await shot(page, 'b5-6-customer-double-payment');
    const custAAfter = await f.owner.get(`/customers/${custA.id}`);
    const custAPayments = Number(sql(`select count(*) from customer_payments where customer_id=${custA.id}`));
    const custAPosts = posts.filter((p) => p.path === `/api/v1/customers/${custA.id}/payments`);

    // ── The bill's row (Bills page): Record Payment -> Rs 4,000, bill by bill on it, double-clicked ──
    await page.goto(`${WEB}/bills`);
    await page.getByRole('button', { name: `Record payment for ${billB.billNumber}` }).click({ timeout: 20000 });
    const rowDialog = page.getByRole('dialog').filter({ has: page.getByRole('heading', { name: 'Record Payment' }) });
    await rowDialog.getByPlaceholder('Enter amount').fill('4000');
    await rowDialog.getByRole('button', { name: 'Record Payment' }).dblclick();
    await sleep(1500);
    await shot(page, 'b5-6-bill-double-pay');
    const billBAfter = await f.owner.get(`/bills/${billB.id}`);
    const custBAfter = await f.owner.get(`/customers/${custB.id}`);
    const custBPayments = Number(sql(`select count(*) from customer_payments where customer_id=${custB.id}`));
    const billPosts = posts.filter((p) => p.path === `/api/v1/customers/${custB.id}/payments`);

    const details = {
      customersPage: {
        postRequests: custAPosts.length,
        customerPaymentRows: custAPayments,
        dueBefore: 10000,
        dueAfter: custAAfter.totalDue,
        expectedDue: 6000,
      },
      billRow: {
        postRequests: billPosts.length,
        sent: billPosts.map((p) => ({ amount: p.body.amount, allocation: p.body.allocation, billId: p.body.billId })),
        customerPaymentRows: custBPayments,
        payments: (billBAfter.payments ?? []).map((p) => ({ amount: p.amount, mode: p.paymentMode })),
        billDueAfter: billBAfter.dueAmount,
        customerDueAfter: custBAfter.totalDue,
        expectedDue: 6000,
      },
    };
    const aOk = Number(custAAfter.totalDue) === 6000 && custAPayments === 1;
    const bOk = Number(billBAfter.dueAmount) === 6000 && (billBAfter.payments ?? []).length === 1 && custBPayments === 1
      && billPosts[0]?.body.billId === billB.id;
    verdict(ID, aOk && bOk,
      aOk && bOk
        ? 'Each double-click recorded one Rs 4,000 payment (due 6,000).'
        : [
          !aOk && `Customers page: double-click sent ${custAPosts.length} POSTs, ${custAPayments} payment rows, due 10,000 -> ${custAAfter.totalDue}`,
          !bOk && `Bill's row: double-click Record Payment sent ${billPosts.length} POSTs, ${(billBAfter.payments ?? []).length} payments, bill due 10,000 -> ${billBAfter.dueAmount}`,
        ].filter(Boolean).join('; '),
      details);
  } finally {
    await browser.close();
  }
});
