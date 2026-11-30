// B5-9: the Bill Ledger loads only the newest 1,000 bills (getAll(0, 1000)); its receivables,
// outstanding count and search cover only those.
//
// Since 30 Oct 2026 the Bills page reads one page of slim rows at a time (GET /bills?view=rows,
// searched on the server) and its figures from GET /bills/summary, worked out over every bill.
//
// Seed (through the API): 12 older credit bills of Rs 500 due each (customer "Old Due Customer",
// back-dated 40 days in SQL), then 1,000 newer bills, every 10th of them Rs 100 due.
// Correct behaviour asserted: the page asks for one page of rows (not 1,000), which counts all
// 1,012 bills; TOTAL RECEIVABLES and OUTSTANDING BILLS equal the database's figures for ACTIVE
// bills; and searching an old bill's number, or its customer, finds it.
import {
  WEB, createFirm, createProduct, createCustomer, pool, launch, newContext, signIn, shot, verdict, run, sleep, sql,
} from './lib.mjs';

const ID = 'B5-9';
const OLD = 12;
const NEW = 1000;

await run(ID, async () => {
  const f = await createFirm('b59');
  const products = await pool([1, 2, 3, 4, 5], 5, (i) => createProduct(f.owner, `Ledger Item ${i}`, 100, 100000));
  const oldCust = await createCustomer(f.owner, 'Old Due Customer');
  const newCust = await createCustomer(f.owner, 'New Due Customer');

  const t0 = Date.now();
  const oldBills = [];
  for (let i = 0; i < OLD; i++) {
    // Rs 500 total, nothing paid.
    oldBills.push(await f.owner.post('/bills', { customerId: oldCust.id, items: [{ productId: products[i % 5].id, quantity: 5 }], paidAmount: 0 }));
  }
  sql(`update bills set created_at = created_at - interval '40 days' where id in (${oldBills.map((b) => b.id).join(',')})`);
  await pool([...Array(NEW).keys()], 6, (i) => {
    const p = products[i % 5];
    return i % 10 === 0
      ? f.owner.post('/bills', { customerId: newCust.id, items: [{ productId: p.id, quantity: 1 }], paidAmount: 0 }) // Rs 100 due
      : f.owner.post('/bills', { items: [{ productId: p.id, quantity: 1 }], paidAmount: 100, paymentMode: 'CASH' });
  });
  const seedMs = Date.now() - t0;

  const [dbBills, dbReceivable, dbOutstanding] = sql(
    `select count(*), coalesce(sum(due_amount) filter (where status='ACTIVE'),0), count(*) filter (where status='ACTIVE' and due_amount>0) from bills where shop_id=${f.shopId}`,
  ).split('|');
  const fmt = (n) => `Rs. ${Number(n).toLocaleString('en-IN', { minimumFractionDigits: 2 })}`;

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    const rowsAnswer = (q) => (r) => {
      const u = new URL(r.url());
      return u.pathname === '/api/v1/bills' && u.searchParams.get('view') === 'rows' && (q === undefined || u.searchParams.get('q') === q);
    };
    // The rows and the figures (read alongside them) both answered.
    const [billsResp] = await Promise.all([
      page.waitForResponse(rowsAnswer(), { timeout: 30000 }),
      page.waitForResponse((r) => new URL(r.url()).pathname === '/api/v1/bills/summary', { timeout: 30000 }),
      page.goto(WEB + '/bills'),
    ]);
    const reqUrl = new URL(billsResp.url());
    const firstPage = await billsResp.json();
    const loaded = firstPage.content.length;
    const stat = (label) => page.getByText(label, { exact: true }).locator('xpath=following-sibling::div[1]').innerText();
    await page.getByText('TOTAL RECEIVABLES', { exact: true }).waitFor();
    await sleep(800);
    const receivablesShown = (await stat('TOTAL RECEIVABLES')).trim();
    const outstandingShown = (await stat('OUTSTANDING BILLS')).trim();
    await shot(page, 'b5-9-bills-1000-cap');
    const oldNumber = oldBills[0].billNumber;
    await Promise.all([
      page.waitForResponse(rowsAnswer(oldNumber), { timeout: 15000 }),
      page.getByPlaceholder('Search bills by bill # or customer name...').fill(oldNumber),
    ]);
    await sleep(400);
    // The table shows bill numbers as "#<number>".
    const oldFound = await page.getByText(`#${oldNumber}`, { exact: true }).count();
    await Promise.all([
      page.waitForResponse(rowsAnswer('Old Due Customer'), { timeout: 15000 }),
      page.getByPlaceholder('Search bills by bill # or customer name...').fill('Old Due Customer'),
    ]);
    await sleep(400);
    const oldCustRows = await page.getByText('Old Due Customer', { exact: true }).count();
    await shot(page, 'b5-9-bills-search-old-due');
    const custDue = (await f.owner.get(`/customers/${oldCust.id}`)).totalDue;

    const details = {
      seededBills: Number(dbBills),
      seedMs,
      billsRequest: `${reqUrl.pathname}?${reqUrl.searchParams.toString()}`,
      billsLoadedByPage: loaded,
      billsCountedByPage: firstPage.totalElements,
      totalReceivables: { shown: receivablesShown, database: fmt(dbReceivable) },
      outstandingBills: { shown: outstandingShown, database: Number(dbOutstanding) },
      oldDueCustomer: { billsWithDue: OLD, customerTotalDue: custDue, rowsFoundBySearch: oldCustRows },
      searchOldBillNumber: { billNumber: oldNumber, found: oldFound > 0 },
    };
    const onePage = Number(reqUrl.searchParams.get('size')) <= 100 && firstPage.totalElements === Number(dbBills);
    const correct = onePage && receivablesShown === fmt(dbReceivable) && outstandingShown === String(Number(dbOutstanding))
      && oldFound > 0 && oldCustRows > 0;
    verdict(ID, correct,
      correct
        ? `${dbBills} bills, read one page at a time (${loaded} rows of ${firstPage.totalElements}): receivables ${receivablesShown} and ${outstandingShown} outstanding match the database, and the old bill was found by its number and its customer.`
        : `${dbBills} bills: the first page asked ${reqUrl.searchParams.toString()} and loaded ${loaded} of ${firstPage.totalElements}; the page shows TOTAL RECEIVABLES ${receivablesShown} / ${outstandingShown} outstanding vs database ${fmt(dbReceivable)} / ${Number(dbOutstanding)}; old bill ${oldNumber} (Rs 500 due) ${oldFound ? 'found' : 'not found'} by search, its customer's rows ${oldCustRows}.`,
      details);
  } finally {
    await browser.close();
  }
});
