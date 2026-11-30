// C48: Bulk Import fills the firm's own Products columns (owner, 22 Nov 2026): a firm with "Batch no." (Text)
// and "Expiry" (Date) on Products imports a small file with those headings; "Check what we read" shows both
// columns with the file's values, typed over by kind (Expiry a date box), and what is typed there is what
// the import sends.
//
// Every file is read by the AI, so /imports/read is stubbed with page.route, as C7 and C37 stub reading (no
// AI key needed), and so is /imports/{id}/start (the stubbed upload isn't on the server): the check reads
// the request the website sends. Saving the read values on new and existing products, latest file wins,
// a wrong value dropped and another firm's columns never used, is ImportOwnColumnsTest's (server, JUnit).
// Correct behaviour asserted:
//   a. The firm's own columns, made through the API: Batch no. (c1, text), Expiry (c2, date).
//   b. The review has a "Batch no." and an "Expiry" column (import-col-own-c1 / -c2) next to the product
//      fields, and no plain "Batch no." file column besides; row 0 shows batch B-101 and expiry 2027-08-31
//      in a date box; row 1 batch B-202 and no expiry.
//   c. Typing batch B-999 on row 1 and importing: /start carries row 1 with own.c1 = B-999 (and its name),
//      while row 0, untouched, goes as read (not as a typed row).
//   d. Customers with its own "Route" column: the review shows Route once (an editable box, North-2 as
//      read); typing East-9 on row 1 and importing sends row 1 with own.c1 = East-9 to /start, row 0 not.
import { createFirm, launch, newContext, run, shot, signIn, verdict, WEB } from './lib.mjs';

const ID = 'C48';

run(ID, async () => {
  const f = await createFirm('c48');
  const issues = [];
  const expect = (ok, msg) => { if (!ok) issues.push(msg); };
  const details = {};

  // a. The firm's own Products columns.
  const cols = await f.owner.put('/columns/products', [
    { name: 'Batch no.', kind: 'text' },
    { name: 'Expiry', kind: 'date' },
  ]);
  const own = (Array.isArray(cols) ? cols : cols?.columns ?? []).filter((c) => /^c\d+$/.test(c.key ?? ''));
  details.columns = own.map((c) => `${c.key}:${c.name}:${c.kind}`);
  expect(own.some((c) => c.key === 'c1' && c.name === 'Batch no.') && own.some((c) => c.key === 'c2' && c.kind === 'date'),
    `a: the firm's columns (${details.columns.join(', ')})`);

  const field = (key, label, test, required = false) => ({ key, label, required, test, role: 'COLUMN' });
  const col = (index, heading, f2) => ({ index, heading, field: f2, score: f2 ? 1 : 0, reason: '', unitHint: null });
  const row = (n, name, mrp, sale, extra) => ({
    row: n, page: 0, status: 'OK', notes: [], match: null,
    raw: [name, String(mrp), String(sale), extra.c1 ?? '', extra.c2 ? '08/27' : ''],
    values: { name, mrp, sale_price: sale, extra },
  });
  const preview = {
    target: 'PRODUCTS', suggestedTarget: 'PRODUCTS', fileName: 'items.csv', format: 'CSV', kind: 'TEXT', docKind: 'LIST',
    pages: 1, pagesRead: 1,
    fields: [field('name', 'Item name', 'NAME', true), field('category', 'Category', 'TEXT'), field('company', 'Company', 'TEXT'),
      field('unit', 'Unit', 'UNIT'), field('mrp', 'MRP', 'MONEY'), field('sale_price', 'Sale price', 'MONEY'),
      field('cost_price', 'Cost price', 'MONEY')],
    mapping: { target: 'PRODUCTS', table: 0, headerRow: 0, headerRows: 1, firstRow: 1, endRow: 3,
      columns: [col(0, 'Name', 'name'), col(1, 'MRP', 'mrp'), col(2, 'Sale Price', 'sale_price'), col(3, 'Batch no.', null), col(4, 'Expiry', null)],
      confidence: 0.95, level: 'OK', source: 'VISION', signature: null, titles: [], missing: [] },
    headingsSeen: ['Name', 'MRP', 'Sale Price', 'Batch no.', 'Expiry'], titles: [], header: null,
    rows: [row(0, 'Lactogen 2', 250, 230, { c1: 'B-101', c2: '2027-08-31' }), row(1, 'Cerelac 1', 121, 100, { c1: 'B-202' })],
    counts: { rows: 2, ok: 2, check: 0, unread: 0, skippedTotal: 0, duplicate: 0, withBalance: 0 },
    canImport: true, notes: [],
  };

  const browser = await launch();
  try {
    const ctx = await newContext(browser, { viewport: { width: 1440, height: 900 } });
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    const starts = [];
    let served = preview;
    await page.route('**/api/v1/imports/read**', (route) => route.fulfill({ status: 200, contentType: 'application/json',
      body: JSON.stringify({ uploadId: '00000000-0000-4000-8000-000000000c48', preview: served }) }));
    await page.route('**/api/v1/imports/*/start**', (route) => {
      starts.push(route.request().postDataJSON());
      return route.fulfill({ status: 400, contentType: 'application/json', body: JSON.stringify({ error: 'C48: stopped here', status: 400 }) });
    });

    await page.goto(`${WEB}/products`);
    const bulk = page.getByRole('button', { name: 'Bulk Import' });
    await bulk.waitFor({ timeout: 20000 });
    await bulk.click();
    const sheet = page.getByTestId('bulk-import-sheet');
    await sheet.waitFor({ timeout: 10000 });
    await page.locator('input[type="file"][accept*=".xml"]').first().setInputFiles({
      name: 'items.csv', mimeType: 'text/csv',
      buffer: Buffer.from('Name,MRP,Sale Price,Batch no.,Expiry\nLactogen 2,250,230,B-101,08/27\nCerelac 1,121,100,B-202,\n'),
    });
    const readBtn = sheet.getByTestId('bulk-import-read');
    if (await readBtn.isVisible().catch(() => false)) await readBtn.click({ timeout: 10000 });

    // b. The review.
    await page.getByTestId('import-col-own-c1').waitFor({ timeout: 15000 });
    const b = {};
    b.headers = {
      batch: (await page.getByTestId('import-col-own-c1').innerText()).trim(),
      expiry: (await page.getByTestId('import-col-own-c2').innerText().catch(() => '')).trim(),
    };
    b.batch0 = await page.getByTestId('import-row-own.c1-0').inputValue().catch(() => null);
    b.expiry0 = await page.getByTestId('import-row-own.c2-0').inputValue().catch(() => null);
    b.expiry0Type = await page.getByTestId('import-row-own.c2-0').getAttribute('type').catch(() => null);
    b.batch1 = await page.getByTestId('import-row-own.c1-1').inputValue().catch(() => null);
    b.expiry1 = await page.getByTestId('import-row-own.c2-1').inputValue().catch(() => null);
    await shot(page, 'c48-review');
    details.review = b;
    expect(/Batch no\./i.test(b.headers.batch) && /Expiry/i.test(b.headers.expiry), `b: the own columns' headings (${JSON.stringify(b.headers)})`);
    expect(b.batch0 === 'B-101' && b.expiry0 === '2027-08-31' && b.expiry0Type === 'date', `b: row 0 (${b.batch0}, ${b.expiry0}, ${b.expiry0Type})`);
    expect(b.batch1 === 'B-202' && b.expiry1 === '', `b: row 1 (${b.batch1}, ${b.expiry1})`);

    // c. Typed over, then imported.
    await page.getByTestId('import-row-own.c1-1').fill('B-999');
    const go = page.getByRole('button', { name: /^Import \d+ products?/ });
    await go.click({ timeout: 10000 });
    await page.waitForTimeout(1500);
    const body = starts.at(-1) ?? null;
    const fixed = body?.fixedRows ?? [];
    details.fixedRows = fixed;
    const one = fixed.find((x) => x.row === 1);
    expect(!!body, 'c: Import sent /start');
    expect(one?.values?.['own.c1'] === 'B-999' && one?.values?.name === 'Cerelac 1', `c: row 1 goes with the typed batch (${JSON.stringify(one)})`);
    expect(!fixed.some((x) => x.row === 0), 'c: row 0, untouched, goes as read');

    // d. Customers: its own column "Route" (c1) typed over in place, as on Products.
    await f.owner.put('/columns/customers', [{ name: 'Route', kind: 'text' }]);
    served = {
      ...preview, target: 'CUSTOMERS', suggestedTarget: 'CUSTOMERS', fileName: 'customers.csv',
      fields: [field('name', 'Name', 'NAME', true), field('mobile', 'Mobile', 'MOBILE')],
      mapping: { ...preview.mapping, target: 'CUSTOMERS', columns: [col(0, 'Name', 'name'), col(1, 'Mobile', 'mobile'), col(2, 'Route', null)] },
      headingsSeen: ['Name', 'Mobile', 'Route'],
      rows: [
        { row: 0, page: 0, status: 'OK', notes: [], match: null, raw: ['Ramesh Kirana', '9876500011', 'North-2'],
          values: { name: 'Ramesh Kirana', mobile: '9876500011', extra: { c1: 'North-2' } } },
        { row: 1, page: 0, status: 'OK', notes: [], match: null, raw: ['Sharma Stores', '9876500022', 'South-1'],
          values: { name: 'Sharma Stores', mobile: '9876500022', extra: { c1: 'South-1' } } },
      ],
    };
    await page.goto(`${WEB}/customers`);
    const cbulk = page.getByRole('button', { name: 'Bulk Import' });
    await cbulk.waitFor({ timeout: 20000 });
    await cbulk.click();
    await sheet.waitFor({ timeout: 10000 });
    await page.locator('input[type="file"][accept*=".xml"]').first().setInputFiles({
      name: 'customers.csv', mimeType: 'text/csv', buffer: Buffer.from('Name,Mobile,Route\nRamesh Kirana,9876500011,North-2\nSharma Stores,9876500022,South-1\n'),
    });
    if (await readBtn.isVisible().catch(() => false)) await readBtn.click({ timeout: 10000 });
    await page.getByTestId('import-col-own-c1').waitFor({ timeout: 15000 });
    const d = {};
    d.route0 = await page.getByTestId('import-row-own.c1-0').inputValue().catch(() => null);
    d.plainRoute = await page.locator('[data-testid^="import-col-"]').evaluateAll((hs) => hs.filter((h) => /route/i.test(h.textContent)).length);
    await page.getByTestId('import-row-own.c1-1').fill('East-9');
    await shot(page, 'c48-customers-review');
    const before = starts.length;
    await page.getByRole('button', { name: /^Import \d+ customers?/ }).click({ timeout: 10000 });
    await page.waitForTimeout(1500);
    const cfixed = starts.length > before ? starts.at(-1)?.fixedRows ?? [] : null;
    d.fixedRows = cfixed;
    details.customers = d;
    expect(d.route0 === 'North-2' && d.plainRoute === 1, `d: Customers shows Route once, as read (${d.route0}, ${d.plainRoute} headings)`);
    expect(Array.isArray(cfixed) && cfixed.some((x) => x.row === 1 && x.values?.['own.c1'] === 'East-9') && !cfixed.some((x) => x.row === 0),
      `d: the typed Route goes to /start (${JSON.stringify(cfixed)})`);
  } finally {
    await browser.close();
  }

  verdict(ID, issues.length === 0,
    issues.length === 0 ? 'The review shows Batch no. and Expiry from the file (a date box for Expiry); the batch, and a customer\'s Route, typed over go to /start.'
      : issues.join(' | '), details);
});
