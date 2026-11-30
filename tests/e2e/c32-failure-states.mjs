// C32: a read that fails says so, with Retry (never an empty firm or made-up zeros), and the other
// fixes from the speed scan's bug list (31 Oct 2026).
//
// Each failure is made in the browser (Playwright answers the first read with a 500); the server is real.
// Correct behaviour asserted:
//   (a) Bills: the list and the figures fail → "Couldn't load the bills." with Retry (not "No bills
//       found"), the cards show "—" (not Rs. 0.00); Retry shows the bill and the figures;
//   (b) Customers: the list fails → "Couldn't load the customers." (not "No customers found"); Retry shows the customer;
//       a file over 10 MB is refused before anything is uploaded;
//   (c) Purchases: cut on 9 Nov 2026 (the Purchases page was removed on 8 Nov);
//   (d)-(g) Dashboard, Reports, the admin console and the catalogue were cut with those pages.
import { API, WEB, createCustomer, createFirm, createProduct, hostOrigin, launch, newContext, rand, run, shot, signIn, sleep, verdict, DIR } from './lib.mjs';
import fs from 'node:fs';
import path from 'node:path';

const ID = 'C32';
const SECRETS = JSON.parse(fs.readFileSync(path.join(DIR, 'run', 'secrets.json'), 'utf8'));

/** Answers the first GET whose path is `pathname` with a 500; later ones go through. Returns how many failed. */
async function failOnce(page, pathname) {
  const state = { failed: 0 };
  await page.route((url) => url.pathname === pathname, async (route) => {
    if (route.request().method() === 'GET' && state.failed === 0) {
      state.failed += 1;
      return route.fulfill({ status: 500, contentType: 'application/json', body: '{"error":"Made to fail by C32"}' });
    }
    return route.continue();
  });
  return state;
}

const visible = async (loc) => (await loc.count()) > 0 && loc.first().isVisible();

await run(ID, async () => {
  const f = await createFirm('c32');
  const r = rand();
  const rice = await createProduct(f.owner, `Rice ${r}`, 60, 50);
  const oil = await createProduct(f.owner, `Oil ${r}`, 150, 50);
  const cust = await createCustomer(f.owner, `Cust ${r}`);
  const bill = await f.owner.post('/bills', { customerId: cust.id, items: [{ productId: rice.id, quantity: 1 }], paidAmount: 0 });
  const details = { firm: f.subdomain, bill: bill.billNumber };
  const results = {};

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);

    // (a) Bills
    {
      const list = await failOnce(page, '/api/v1/bills');
      const figures = await failOnce(page, '/api/v1/bills/summary');
      await page.goto(`${WEB}/bills`);
      const failed = page.getByText("Couldn't load the bills.");
      await failed.waitFor({ timeout: 20000 });
      const dashes = await page.getByText('—', { exact: true }).count();
      const noBills = await visible(page.getByText('No bills found'));
      await shot(page, 'c32-a-bills-failed');
      await failed.getByRole('button', { name: 'Retry' }).click();
      await page.getByText(`#${bill.billNumber}`).first().waitFor({ timeout: 20000 });
      await sleep(500);
      const dashesAfter = await page.getByText('—', { exact: true }).count();
      results.a = { listFailed: list.failed, figuresFailed: figures.failed, dashes, noBills, dashesAfter };
      results.a.ok = list.failed === 1 && figures.failed === 1 && dashes >= 4 && !noBills && dashesAfter < dashes;
      await page.unrouteAll({ behavior: 'ignoreErrors' });
    }

    // (b) Customers, and a file too big to import
    {
      const list = await failOnce(page, '/api/v1/customers');
      await page.goto(`${WEB}/customers`);
      const failed = page.getByText("Couldn't load the customers.");
      await failed.waitFor({ timeout: 20000 });
      const noCustomers = await visible(page.getByText('No customers found'));
      await failed.getByRole('button', { name: 'Retry' }).click();
      await page.getByText(cust.name, { exact: true }).first().waitFor({ timeout: 20000 });
      let uploads = 0;
      // Every import now goes up to /imports/read (the old /bulk-import endpoints are gone).
      page.on('request', (req) => { if (req.url().includes('/api/v1/imports/')) uploads += 1; });
      await page.locator('input[type="file"]').first().setInputFiles({
        name: 'customers.csv', mimeType: 'text/csv', buffer: Buffer.alloc(11 * 1024 * 1024, 'a'),
      });
      const tooBig = page.getByText(/This file is 11\.0 MB\. Import files up to 10 MB\./);
      await tooBig.waitFor({ timeout: 10000 });
      await shot(page, 'c32-b-import-too-big');
      await sleep(1000);
      results.b = { listFailed: list.failed, noCustomers, uploads };
      results.b.ok = list.failed === 1 && !noCustomers && uploads === 0;
      await page.unrouteAll({ behavior: 'ignoreErrors' });
    }

    await ctx.close();

    Object.assign(details, results);
    const failedParts = Object.entries(results).filter(([, v]) => !v.ok).map(([k]) => k);
    const ok = failedParts.length === 0;
    return verdict(ID, ok,
      ok ? 'Bills and Customers each said their read failed (with Retry, "—" for figures, no '
        + 'empty-firm text) and Retry filled them; an 11 MB import was refused before upload.'
        : `parts that failed: ${failedParts.join(', ')}`,
      details);
  } finally { await browser.close(); }
});
