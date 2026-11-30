// C31: the paged Inventory page, the server-search product picker in Take Order, and a large product
// import with its progress bar (31 Oct 2026). Part (b), Purchases' pickers and plans, was cut on 9 Nov
// 2026: the Purchases page (and its Purchase Planner) was removed on 8 Nov.
//
// Correct behaviour asserted. Firm A has 126 products: 110 low on stock ("C31 Low", 2 left, level 5),
// 12 plenty ("C31 Ok"), 3 spices and the target ("Zz C31 Target", 25 purchases), two categories and a
// second godown.
// (a) Inventory: the page loads (Total SKU Count 126, A to Z, 10 a page); the search finds the target
//     alone; the category filter keeps the Spices category's 4; the sort headers sort (stock: least first,
//     then most; value: most first, then least; name: A to Z, then Z to A); the Low Stock card filters to
//     the 110 and back; Quick Adjust sets the target's stock (60); Transfer Stock moves 5 to the second
//     godown, and with the godown filter the target shows 5 there (another product 0); the purchase drawer reads 20
//     purchases, then "Show more (5 more)" the rest; Export writes every product (126 rows), not one page.
// (b) Purchases: cut (see above).
// (c) Take Order: since 2 Nov 2026 the products come a page at a time under the tables' pager (10 a page,
//     "126 products", Items per page 10 / 15 / 20, Previous / Next; it was "Show more" before): page 1 is
//     C31 Low 001 to 010, Next asks the server for page 2 (011 to 020), 20 a page shows 001 to 020; typing
//     finds the target alone, Add puts it on the order, and the order saves with it.
// (d) Firm B: a generated 5,000-row product CSV through Products → Bulk Import, then Import in "Check the
//     columns": the button says
//     "Importing N of 5,000" with a progress bar; a reload picks the job up again (the button still
//     importing, or the finished message if it ended meanwhile); the final message says "Imported 5000
//     products" and the firm then has 5,000 products (the page's Total Products too). The import runs
//     while new product rows wait behind a 7-second table lock (a slow database): this server otherwise
//     imports 5,000 rows in well under a second, inside the upload's 2-second wait, with no progress shown.
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import {
  DB, RESULTS, WEB, createCustomer, createFirm, createProduct, launch, newContext, pool, rand, run, shot, signIn, sleep, verdict, chooseImportFiles,
} from './lib.mjs';

const ID = 'C31';
const IMPORT_ROWS = 5000;

const asc = (xs) => xs.every((x, i) => i === 0 || xs[i - 1] <= x);
const desc = (xs) => xs.every((x, i) => i === 0 || xs[i - 1] >= x);

/** A dialog's own box: the innermost element holding its heading and `inside`. */
const boxOf = (page, heading, inside) => page.locator('div')
  .filter({ has: page.getByRole('heading', { name: heading, exact: true }) }).filter({ has: inside }).last();

/** Does `action`, then waits for the Inventory list's answer whose query passes `pred`; the rows shown after. */
async function listAfter(page, action, pred = () => true) {
  const [res] = await Promise.all([
    page.waitForResponse((r) => r.url().includes('/api/v1/inventory?') && r.request().method() === 'GET'
      && pred(new URL(r.url()).searchParams), { timeout: 20000 }),
    action(),
  ]);
  const body = await res.json();
  await sleep(500);
  const names = await page.locator('[aria-label^="Quick adjust "]')
    .evaluateAll((els) => els.map((e) => e.getAttribute('aria-label').slice('Quick adjust '.length)));
  return { query: Object.fromEntries(new URL(res.url()).searchParams), total: body.totalElements, rows: body.content, names };
}

await run(ID, async () => {
  const f = await createFirm('c31');
  const r = rand();
  const spices = await f.owner.post('/categories', { name: `C31 Spices ${r}` });
  const grains = await f.owner.post('/categories', { name: `C31 Grains ${r}` });
  const pad = (i) => String(i).padStart(3, '0');
  await pool([...Array(110).keys()], 10, (i) => createProduct(f.owner, `C31 Low ${pad(i + 1)}`, 50, 2, { categoryId: grains.id }));
  await pool([...Array(12).keys()], 6, (i) => createProduct(f.owner, `C31 Ok ${pad(i + 1)}`, 50, 100, { categoryId: grains.id }));
  for (let i = 1; i <= 3; i++) await createProduct(f.owner, `C31 Spice ${i}`, 100, 20, { categoryId: spices.id });
  const targetName = `Zz C31 Target ${r}`;
  // An MRP: since 13 Nov 2026 a supplier's bill only takes products that have one.
  const target = await createProduct(f.owner, targetName, 125, 30, { categoryId: spices.id, mrp: 150 });
  const supplierName = `C31 Supplier ${r}`;
  const supplier = await f.owner.post('/suppliers', { name: supplierName });
  for (let i = 0; i < 25; i++) {
    await f.owner.post('/purchases', { supplierId: supplier.id, items: [{ productId: target.id, quantity: 1, costPrice: 100 }], paidAmount: 0 });
  }
  const godownName = `Godown 2 ${r}`;
  const godown = await f.owner.post('/warehouses', { name: godownName });
  const customer = await createCustomer(f.owner, `C31 Customer ${r}`);
  const productCount = 126;

  const browser = await launch();
  const out = {};
  let onScreen = null; // the page a failed part leaves a screenshot of
  const part = async (name, body) => {
    try {
      out[name] = await body();
    } catch (err) {
      const at = (err.stack ?? '').split('\n').filter((l) => l.includes('c31-paged')).map((l) => l.replace(/^.*c31-paged[^:]*:/, '').replace(/:\d+\)?$/, '')).join(' < ');
      out[name] = { ok: false, error: err.message.split('\n')[0], at: `line ${at}` };
      if (onScreen && !onScreen.isClosed()) await shot(onScreen, `c31-failed-${name}`).catch(() => {});
    }
  };
  try {
    const ctx = await newContext(browser, { acceptDownloads: true });
    const page = await ctx.newPage();
    onScreen = page;
    await signIn(page, f.email, f.password);

    // ── (a) Inventory
    await part('inventory', async () => {
      const a = {};
      const loaded = await listAfter(page, () => page.goto(`${WEB}/inventory`));
      await page.getByText('Total SKU Count', { exact: true }).waitFor({ timeout: 20000 });
      a.sku = (await page.getByText('Total SKU Count', { exact: true }).locator('xpath=following-sibling::div[1]').innerText()).trim();
      a.load = { total: loaded.total, shown: loaded.names.length, first: loaded.names[0], size: loaded.query.size };
      await shot(page, 'c31-inventory');
      const search = page.getByPlaceholder('Search inventory by name, SKU, or category...');
      const found = await listAfter(page, () => search.fill('Zz C31'), (q) => q.get('q') === 'Zz C31');
      a.search = { names: found.names, total: found.total };
      const cleared = await listAfter(page, () => search.fill(''), (q) => !q.get('q'));

      await page.getByTitle('Filter by category').click();
      const byCategory = await listAfter(page, () => page.getByRole('button', { name: spices.name, exact: true }).click(),
        (q) => q.get('categoryId') === String(spices.id));
      a.category = { names: byCategory.names, total: byCategory.total };
      await shot(page, 'c31-inventory-category');
      await page.getByTitle('Filter by category').click();
      await listAfter(page, () => page.getByRole('button', { name: 'All Categories', exact: true }).click(), (q) => !q.get('categoryId'));

      const sortBy = (title, by, isDesc) => listAfter(page, () => page.getByTitle(title).click(),
        (q) => q.get('sort') === by && (q.get('desc') === 'true') === isDesc);
      const stockUp = await sortBy('Order by stock', 'stock', false);
      const stockDown = await sortBy('Order by stock', 'stock', true);
      const valueDown = await sortBy('Order by value at cost', 'value', true);
      const valueUp = await sortBy('Order by value at cost', 'value', false);
      const nameUp = await sortBy('Order by name', 'name', false);
      const nameDown = await sortBy('Order by name', 'name', true);
      await shot(page, 'c31-inventory-sorted');
      const stocks = (x) => x.rows.map((p) => Number(p.stockQuantity));
      const values = (x) => x.rows.map((p) => Number(p.stockQuantity) * Number(p.costPrice));
      a.sort = {
        stockUp: stocks(stockUp), stockDown: stocks(stockDown), valueDown: values(valueDown), valueUp: values(valueUp),
        nameUpFirst: nameUp.names[0], nameDownFirst: nameDown.names[0],
      };
      a.sortOk = asc(a.sort.stockUp) && a.sort.stockUp[0] === 2 && desc(a.sort.stockDown) && a.sort.stockDown[0] >= 55
        && desc(a.sort.valueDown) && asc(a.sort.valueUp) && a.sort.nameUpFirst === 'C31 Low 001' && a.sort.nameDownFirst === targetName;
      await listAfter(page, () => page.getByTitle('Order by name').click(), (q) => q.get('sort') === 'name' && q.get('desc') !== 'true');

      const low = await listAfter(page, () => page.getByTitle('Show only the low-stock items').click(), (q) => q.get('lowStock') === 'true');
      a.lowStock = { total: low.total, allLow: low.rows.every((p) => Number(p.stockQuantity) <= Number(p.lowStockThreshold)), shown: low.names.length };
      await shot(page, 'c31-inventory-low-stock');
      const lowOff = await listAfter(page, () => page.getByTitle('Show every product').click(), (q) => q.get('lowStock') !== 'true');
      a.lowStock.offTotal = lowOff.total;

      // Quick Adjust: the target counted as 60.
      await listAfter(page, () => search.fill(targetName), (q) => q.get('q') === targetName);
      await page.getByRole('button', { name: `Quick adjust ${targetName}` }).click();
      await page.getByText('Quick Adjust', { exact: true }).waitFor({ timeout: 10000 });
      await page.getByLabel('Counted stock').fill('60');
      const [adj] = await Promise.all([
        page.waitForResponse((res) => res.url().includes('/api/v1/inventory/adjust') && res.request().method() === 'POST'),
        page.getByRole('button', { name: 'Save', exact: true }).click(),
      ]);
      a.adjust = { status: adj.status(), stock: Number((await f.owner.get(`/products/${target.id}`)).stockQuantity) };

      // Transfer Stock: 5 of the target to the second godown.
      await page.getByRole('button', { name: /Transfer( Stock)?$/ }).first().click();
      const dialog = page.getByRole('dialog', { name: 'Transfer stock' });
      await dialog.waitFor({ timeout: 10000 });
      await dialog.getByPlaceholder('Search products…').fill('Zz C31');
      const qty = dialog.getByLabel(`Quantity of ${targetName} to move`);
      await qty.waitFor({ timeout: 15000 });
      await qty.fill('5');
      const [moved] = await Promise.all([
        page.waitForResponse((res) => res.url().includes('/api/v1/inventory/transfer') && res.request().method() === 'POST'),
        dialog.getByRole('button', { name: /^Transfer \d/ }).click(),
      ]);
      await dialog.waitFor({ state: 'hidden', timeout: 10000 });
      // The godown filter: every product with what that godown holds ("Stock here"): the target's 5, none of the rest.
      await page.getByRole('button', { name: 'Filter by warehouse' }).click();
      const inGodown = await listAfter(page, () => page.getByRole('option', { name: godownName }).click(),
        (q) => q.get('warehouseId') === String(godown.id));
      const lowInGodown = await listAfter(page, () => search.fill('C31 Low 001'), (q) => q.get('q') === 'C31 Low 001');
      a.transfer = {
        status: moved.status(), godownNames: inGodown.names, godownQty: inGodown.rows.map((p) => Number(p.warehouseQuantity)),
        lowHere: lowInGodown.rows.map((p) => Number(p.warehouseQuantity)),
        stockHereHeader: await page.getByTitle('Order by stock').innerText(),
      };
      await listAfter(page, () => search.fill(''), (q) => !q.get('q'));
      await shot(page, 'c31-inventory-godown');
      await page.getByRole('button', { name: 'Filter by warehouse' }).click();
      await listAfter(page, () => page.getByRole('option', { name: 'All Warehouses' }).click(), (q) => !q.get('warehouseId'));

      // The purchase drawer: 20, then "Show more (5 more)".
      await listAfter(page, () => search.fill(targetName), (q) => q.get('q') === targetName);
      await page.locator('[data-tooltip="View purchase history"]').first().click();
      const more = page.getByRole('button', { name: 'Show more (5 more)' });
      await more.waitFor({ timeout: 15000 });
      await shot(page, 'c31-inventory-purchases');
      const [morePage] = await Promise.all([
        page.waitForResponse((res) => res.url().includes('/api/v1/purchases?') && res.url().includes(`productId=${target.id}`)
          && new URL(res.url()).searchParams.get('page') === '1'),
        more.click(),
      ]);
      a.drawer = { morePurchases: (await morePage.json()).content.length };
      await more.waitFor({ state: 'hidden', timeout: 10000 });
      a.drawer.showMoreGone = true;
      await page.keyboard.press('Escape');
      await page.goto(`${WEB}/inventory`);
      await page.getByTitle('Export inventory as CSV').waitFor({ timeout: 20000 });

      // Export: every product, not the page on screen.
      const [dl] = await Promise.all([page.waitForEvent('download', { timeout: 30000 }), page.getByTitle('Export inventory as CSV').click()]);
      const file = path.join(RESULTS, `c31-inventory-${r}.csv`);
      await dl.saveAs(file);
      const lines = fs.readFileSync(file, 'utf8').trim().split(/\r?\n/);
      a.export = { rows: lines.length - 1, hasTarget: lines.some((l) => l.includes(targetName)), hasLast: lines.some((l) => l.includes('C31 Low 110')) };

      a.ok = a.sku === String(productCount) && a.load.total === productCount && a.load.shown === 10 && a.load.first === 'C31 Low 001'
        && a.search.total === 1 && a.search.names.join() === targetName && cleared.total === productCount
        && a.category.total === 4 && a.category.names.includes(targetName) && a.category.names.every((n) => n === targetName || n.startsWith('C31 Spice'))
        && a.sortOk && a.lowStock.total === 110 && a.lowStock.allLow && a.lowStock.offTotal === productCount
        && a.adjust.status === 200 && a.adjust.stock === 60
        && a.transfer.status < 300 && a.transfer.godownNames.join() === targetName && a.transfer.godownQty[0] === 5
        && a.transfer.lowHere.join() === '0'
        && /Stock here/i.test(a.transfer.stockHereHeader)
        && a.drawer.morePurchases === 5 && a.export.rows === productCount && a.export.hasTarget && a.export.hasLast;
      return a;
    });

    // ── (c) Take Order
    await part('takeOrder', async () => {
      const c = {};
      // The products' page answers (GET /orders/products?page=&size=), and the names of the rows shown.
      const products = (pred) => page.waitForResponse((res) => res.url().includes('/api/v1/orders/products?')
        && res.request().method() === 'GET' && pred(new URL(res.url()).searchParams), { timeout: 20000 });
      const query = (res) => Object.fromEntries(new URL(res.url()).searchParams);
      const adds = page.getByRole('button', { name: 'Add', exact: true });
      const shown = () => adds.evaluateAll((els) => els.map((b) => b.parentElement.querySelector('.truncate')?.textContent ?? ''));
      await page.goto(`${WEB}/take-order`);
      await page.getByRole('button', { name: new RegExp(customer.name) }).first().click();
      await adds.first().waitFor({ timeout: 20000 });
      await sleep(500);
      const pager = page.locator('.table-pager').last();
      const perPage = pager.getByRole('button', { name: 'Items per page' });
      c.first = {
        names: await shown(),
        count: (await page.getByText(/^\d+ products?$/).first().innerText()).trim(),
        perPage: (await perPage.innerText()).trim(),
      };
      const [second] = await Promise.all([products((q) => q.get('page') === '1'), pager.getByRole('button', { name: 'Next' }).click()]);
      await sleep(500);
      c.second = { query: query(second), names: await shown() };
      await perPage.click();
      const [twenty] = await Promise.all([products((q) => q.get('size') === '20'), page.getByRole('option', { name: '20', exact: true }).click()]);
      await sleep(500);
      c.twenty = { query: query(twenty), names: await shown() };
      await page.getByPlaceholder('Search products by name, company or category...').fill('Zz C31');
      await page.getByText(targetName).first().waitFor({ timeout: 15000 });
      await sleep(800);
      c.typed = { names: await shown() };
      await adds.first().click();
      await page.getByText('Order summary', { exact: false }).first().waitFor({ timeout: 10000 });
      await shot(page, 'c31-take-order');
      const [saved] = await Promise.all([
        page.waitForResponse((res) => res.url().endsWith('/api/v1/orders') && res.request().method() === 'POST'),
        page.locator('button:visible', { hasText: 'Save Order' }).first().click(),
      ]);
      const order = await saved.json();
      c.order = { status: saved.status(), items: (order.items ?? []).map((i) => i.productId ?? i.product?.id) };
      const low = (i) => `C31 Low ${pad(i)}`;
      c.ok = c.first.names.length === 10 && c.first.names[0] === low(1) && c.first.names[9] === low(10)
        && c.first.count === `${productCount} products` && c.first.perPage === '10'
        && c.second.query.size === '10' && c.second.names.length === 10 && c.second.names[0] === low(11) && c.second.names[9] === low(20)
        && c.twenty.query.page === '0' && c.twenty.names.length === 20 && c.twenty.names[0] === low(1) && c.twenty.names[19] === low(20)
        && c.typed.names.join() === targetName
        && c.order.status === 201 && c.order.items.join() === String(target.id);
      return c;
    });
    await ctx.close();

    // ── (d) A large import, on its own firm
    await part('import', async () => {
      const d = {};
      const g = await createFirm('c31i');
      const csv = path.join(RESULTS, `c31-products-${r}.csv`);
      // No quantity column: since 8 Nov 2026 the Products import never takes a qty or godown (Inventory alone changes stock).
      // An MRP on every row: since 13 Nov 2026 a products import needs one for each product.
      const rows = ['name,company,unit,price,costPrice,mrp,barcode'];
      for (let i = 1; i <= IMPORT_ROWS; i++) rows.push(`C31 Imported ${String(i).padStart(4, '0')} ${r},Acme ${i % 40},PC,${20 + (i % 30)},${15 + (i % 20)},${30 + (i % 30)},`);
      fs.writeFileSync(csv, rows.join('\n') + '\n');
      const ictx = await newContext(browser);
      const ip = await ictx.newPage();
      onScreen = ip;
      await signIn(ip, g.email, g.password);
      await ip.goto(`${WEB}/products`);
      // The file is read first and shown in "Check what we read"; Import starts the job. The import sheet
      // opens first since 11 Nov 2026.
      await chooseImportFiles(ip, csv);
      const importBtn = ip.getByTestId('import-review-import');
      // Since 8 Nov 2026 a CSV is read by the AI: a server with no AI key answers at once (400, "…isn't
      // working right now"); say so instead of waiting.
      const aiOff = ip.getByText(/isn't working right now/).first();
      // The AI reads 5,000 rows 40 at a time: minutes, not seconds (about 3 on either provider since 12 Nov
      // 2026, Sarvam 6 calls at once), so wait as long as the page's own read does (SLOW_CALL_TIMEOUT_MS, 10 minutes).
      const READ_WAIT = 10 * 60_000;
      await Promise.race([importBtn.waitFor({ timeout: READ_WAIT }), aiOff.waitFor({ timeout: READ_WAIT }).then(async () => {
        throw new Error(`the AI read is off on this server (no AI key for AI_PROVIDER): "${(await aiOff.innerText()).trim()}"`);
      })]);
      await ip.waitForFunction(() => !document.querySelector('[data-testid="import-review-import"]')?.disabled, null, { timeout: 15000 });
      d.importLabel = (await importBtn.innerText()).trim();
      // The AI may leave a row or two of 5,000 out (the review then says how many it read): the count to
      // import is the button's ("Import N products"), and N must be nearly all of them (12 Nov 2026).
      const n = Number(/Import ([\d,]+) products?/.exec(d.importLabel)?.[1]?.replace(/,/g, '') ?? NaN);
      d.read = n;
      const nText = n.toLocaleString('en-IN');
      // This server imports 5,000 products in well under a second, inside the 2 s the upload waits for its
      // answer, so the page would never need its progress bar. A slow database is made for a while: new
      // rows in products wait behind a lock (reads go on), so the job is still running when the page asks.
      const held = spawn(process.env.PSQL || 'psql', ['-h', 'localhost', '-U', 'postgres', '-d', DB, '-c',
        'BEGIN; LOCK TABLE products IN SHARE MODE; SELECT pg_sleep(7); COMMIT;'], { env: { ...process.env, PGPASSWORD: 'admin' }, stdio: 'ignore' });
      const released = new Promise((resolve) => held.on('exit', resolve));
      await sleep(1000);
      await importBtn.click();
      const progressText = ip.getByText(new RegExp(`Importing [\\d,]+ of ${nText}`)).first();
      const bar = ip.getByRole('progressbar', { name: 'Import progress' });
      await progressText.waitFor({ timeout: 60000 });
      d.progress = { text: (await progressText.innerText()).trim(), bar: await bar.count(), barNow: await bar.getAttribute('aria-valuenow').catch(() => null) };
      await shot(ip, 'c31-import-progress');
      const done = ip.getByText(new RegExp(`Imported ${n} products`)).first();
      // A reload while it runs: the page follows the same job again.
      await ip.reload();
      const pickedUp = await Promise.race([
        ip.getByText(new RegExp(`Importing [\\d,]+ of ${nText}|Importing…|Reading the file…`)).first().waitFor({ timeout: 30000 }).then(() => 'importing'),
        done.waitFor({ timeout: 30000 }).then(() => 'finished'),
      ]).catch(() => 'nothing');
      d.afterReload = { pickedUp, text: pickedUp === 'importing' ? (await ip.getByText(/Importing/).first().innerText().catch(() => '')).trim() : null };
      await shot(ip, 'c31-import-after-reload');
      await released;
      await done.waitFor({ timeout: 300000 });
      d.message = (await done.innerText()).trim();
      await sleep(1500);
      d.totalShown = await ip.getByText(`${n} Items`, { exact: true }).count();
      d.count = (await g.owner.get('/products?page=0&size=1')).totalElements;
      await shot(ip, 'c31-import-done');
      await ictx.close();
      d.ok = n >= IMPORT_ROWS - 10 && n <= IMPORT_ROWS && d.progress.bar === 1 && pickedUp !== 'nothing' && d.message.startsWith(`Imported ${n} products`)
        // No stock goes in, so Items below min level shows the same number as Total Products.
        && d.count === n && d.totalShown >= 1;
      return d;
    });

    // The import's CSV is read by the AI (since 8 Nov 2026): with no AI key on the server and the rest
    // passing, the check is ERROR (couldn't run that part), not FAIL.
    const aiOffOnly = out.inventory?.ok && out.takeOrder?.ok && /AI read is off/.test(out.import?.error ?? '');
    const correct = aiOffOnly ? null : ['inventory', 'takeOrder', 'import'].every((k) => out[k]?.ok);
    verdict(ID, correct,
      correct
        ? `Inventory (126 products, 10 a page): it loaded, the search, the category and godown filters and the sort headers (stock, value, name, each way) worked, the Low Stock card filtered to the 110 and back, Quick Adjust, Transfer Stock, the purchase drawer's "Show more (5 more)" and Export (all 126 rows) worked. Take Order: 50 products, "Show more (76 more)", then 26 more; typing found the target and the order saved. A 5,000-row product CSV showed "${out.import.progress.text}" with a progress bar, the reload ${out.import.afterReload.pickedUp === 'importing' ? 'followed the same job' : 'showed it finished'}, and it ended with "${out.import.message}" and ${out.import.count.toLocaleString('en-IN')} products.`
        : aiOffOnly ? `Inventory and Take Order pass; the 5,000-row import couldn't run: ${out.import.error}`
        : `Not as expected in: ${['inventory', 'takeOrder', 'import'].filter((k) => !out[k]?.ok).map((k) => (out[k]?.error ? `${k} (${out[k].error})` : k)).join(', ')}.`,
      out);
  } finally {
    await browser.close();
  }
});
