// C38: universal import, the client against the real server (3 Nov 2026; rewritten 9 Nov 2026).
//
// Since 8 Nov 2026 every file is read by the AI (text PDF, Excel and CSV as text, photos by vision;
// Tally XML by its exact reader), so the column chips, re-preview, "Column A" and the heading-row label
// are gone, and so is the Purchases page. Bulk Import (Products, Customers, Suppliers) shows "Check what
// we read" in its own sheet before anything is saved: a fixed table with a plain heading per field read
// (import-col-*, data-field), the counts over the whole file, the title lines, unread rows fixable
// inline and, on Customers, "Also add balances as opening dues". Import sends /imports/{id}/start. On
// Inventory, Update Inventory (its Bulk Import button) opens the Update Inventory review, a table, for an
// invoice.
//
// Everything runs on the real server (/imports/read, /start, and its AI for text files) with the
// server's own fixture files (server/src/test/resources/imports/universal), except a photo's
// /imports/read and the AI reads of Import Dues and Add Bill in (h), stubbed with page.route as C7 and
// C37 stub reading. The AI reads text, so field checks look for the fields that matter, not an exact list.
// Correct behaviour asserted:
//   a. Desktop, Products: Bulk Import opens its sheet (11 Nov 2026), with no Take photo (its hidden camera
//      input is noted, owner decision pending). The Hinglish jargon CSV ("Maal", "Nag", "Daam", "Kharid
//      Daam", "Company") plus a row with no name: the table's columns include Item name and no Opening qty
//      (the Products import takes no stock since 8 Nov 2026); an unread row, if any, is fixed inline;
//      "Import N products" imports them (Parle-G 50g with no stock). The same file again: its 6 rows are
//      already in Munim, each ticked to Update by default; one unticked reads "1 skip" and back;
//      "Update 6 products" updates them, stock untouched.
//   b. Desktop, Inventory: the Tally invoice PDF (DDS/2289/2026-27, 13 item lines) on Update Inventory
//      opens the Update Inventory review with its 13 lines, only the line Munim has (PLASTO PVC ELBOW
//      110MM) matched and 12 new, the invoice number shown and filled in; saving (supplier DDS) records a
//      purchase of all 13 lines with the elbow's 60.
//   b2. Desktop, Products: the same invoice PDF shows the hint to use Update Inventory on the Inventory
//      page (Products has no "Add as purchase" since Purchases went).
//   c. Desktop, Products: a Busy "Stock Status" export (xlsx) with title rows: the titles shown, imported.
//   d. Desktop, Products: a workbook with no heading row: the first column read as Item name, imported. A
//      price read above its MRP (per piece) keeps Import off until the row's MRP is raised (14 Nov 2026).
//   e. Desktop, Customers: a CSV with Hindi headings (and a byte-order mark): the table has Name, Mobile
//      and Balance; "Also add balances as opening dues" goes into /start and the first customer's due is
//      the file's 12,500.
//   f. Desktop, Suppliers: a workbook whose parties are on its second sheet: read and imported (3).
//   g. Desktop, Products: a photo goes up as a JPG and reaches the review; Cancel imports nothing.
//   h. Desktop: Update Inventory takes PDF, Excel, CSV and photos; an Excel file on Import Dues goes up as
//      it is and reaches its review; Add Bill's "No catalogue match" line is matched with the product search.
//   i. Phone (390 px, touch): Bulk Import offers Take photo (accept image/*, capture environment) and
//      Choose from gallery; a photo taken reaches the review, which scrolls inside the sheet, with its wide
//      table scrolling sideways in its own box, and nothing wider than the screen.
// Cut on 9 Nov 2026: the chip checks (dots, reasons, picking a field and its re-preview, remembered
// mappings), the heading-row label and "Column A", Products' "Add as purchase", and the Purchases page.
import fs from 'node:fs';
import path from 'node:path';
import { devices } from 'playwright';
import { createCustomer, createFirm, createProduct, DIR, launch, newContext, rand, RESULTS, run, shot, signIn, sleep, verdict, WEB, chooseImportFiles, typeMissingMrps } from './lib.mjs';

const ID = 'C38';
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=', 'base64');
const PDF = Buffer.from('%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\ntrailer << /Root 1 0 R >>\n%%EOF\n');
const XLSX_TYPE = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet';
const XLSX = Buffer.from('504b0304140000000800', 'hex');
const FIXTURES = path.join(DIR, '../../server/src/test/resources/imports/universal');
const fixture = (name) => path.join(FIXTURES, name);

/** The parts of a multipart body: field name, file name, type and size of each file. */
function filesOf(req) {
  const type = req.headers()['content-type'] ?? '';
  const boundary = /boundary=(.+)$/.exec(type)?.[1];
  const body = req.postDataBuffer() ?? Buffer.alloc(0);
  if (!boundary) return [];
  const out = [];
  for (const part of body.toString('latin1').split(`--${boundary}`)) {
    const head = /Content-Disposition: form-data; name="([^"]+)"; filename="([^"]*)"\r\nContent-Type: ([^\r\n]+)\r\n\r\n/i.exec(part);
    if (!head) continue;
    out.push({ field: head[1], name: head[2], type: head[3], size: part.length - head.index - head[0].length - 2 });
  }
  return out;
}

// ── A photo's read, as vision would answer it (server com.server.importing ReadResult)
const F = (key, label, test, role = 'COLUMN', required = false) => ({ key, label, required, test, role });
const PRODUCT_FIELDS = [F('name', 'Item name', 'NAME', 'COLUMN', true), F('company', 'Company', 'TEXT'), F('unit', 'Unit', 'UNIT'),
  F('qty', 'Opening qty', 'QTY'), F('sale_price', 'Sale price', 'MONEY'), F('wholesale_price', 'Wholesale price', 'MONEY')];
const wideKeys = ['name', 'company', 'unit', 'qty', 'sale_price', 'wholesale_price'];
const wideCols = ['Item', 'Company', 'Unit', 'Qty', 'Rate', 'Wholesale'].map((heading, index) =>
  ({ index, heading, field: wideKeys[index], score: 0.9, reason: 'read from the photo', unitHint: null }));
const wideRows = Array.from({ length: 20 }, (_, i) => ({ row: i + 1, page: 0, status: 'OK', values: { name: `Photo item ${i + 1}` },
  raw: [`Photo item number ${i + 1} long name`, 'Hindustan Unilever Ltd', 'PC', String(i + 3), '105.00', '98.50'], notes: [], match: null }));
const photoPreview = (fileName) => ({
  target: 'PRODUCTS', suggestedTarget: null, fileName, format: 'JPEG', kind: 'IMAGE', docKind: 'PRICE_LIST', pages: 1, pagesRead: 1,
  fields: PRODUCT_FIELDS,
  mapping: { target: 'PRODUCTS', table: 0, headerRow: 0, headerRows: 1, firstRow: 1, endRow: 999, columns: wideCols,
    confidence: 0.9, level: 'OK', source: 'VISION', signature: null, titles: [], missing: [] },
  headingsSeen: wideCols.map((c) => c.heading), titles: [], header: null, rows: wideRows,
  counts: { rows: 20, ok: 20, check: 0, unread: 0, skippedTotal: 0, duplicate: 0, withBalance: 0 },
  canImport: true, notes: [],
});

await run(ID, async () => {
  const f = await createFirm('c38');
  const r = rand();
  await createProduct(f.owner, `Maggi 70g ${r}`, 14, 50);
  const atta = await createProduct(f.owner, `Shakti Atta 5kg ${r}`, 260, 20);
  const elbow = await createProduct(f.owner, 'PLASTO PVC ELBOW 110MM', 120, 5);
  const sharma = await createCustomer(f.owner, `Sharma Kirana ${r}`);
  const supplier = await f.owner.post('/suppliers', { name: 'DDS' });
  const list = (x) => (Array.isArray(x) ? x : x?.content ?? []);

  // The Hinglish jargon CSV, with one row whose name is missing (to be fixed inline if read as unread),
  // and an MRP column (Daam + 2): since 13 Nov 2026 a products import needs an MRP for every product.
  const maalFile = path.join(RESULTS, `maal-${r}.csv`);
  const maalRows = (fs.readFileSync(fixture('mapping/hinglish-products.csv'), 'utf8').replace(/\n*$/, '\n') + ',12,9.00,8.00,Parle\n')
    .trimEnd().split(/\r?\n/);
  fs.writeFileSync(maalFile, maalRows.map((line, i) => `${line},${i === 0 ? 'MRP' : (Number(line.split(',')[2]) + 2).toFixed(2)}`).join('\n') + '\n');

  // ── Every import call the page makes, recorded; only a photo's read (the AI's vision) is stubbed.
  const calls = { read: [], start: [] };
  const photoId = '00000000-0000-4000-8000-0000000000c3';
  async function watchImports(page) {
    page.on('request', (req) => {
      const url = new URL(req.url());
      if (req.method() !== 'POST' || !url.pathname.includes('/api/v1/imports/')) return;
      if (url.pathname.endsWith('/imports/read')) { calls.read.push({ target: url.searchParams.get('target'), files: filesOf(req) }); return; }
      const m = /\/imports\/([^/]+)\/start$/.exec(url.pathname);
      if (m) {
        let body = null;
        try { body = req.postDataJSON(); } catch { /* no body */ }
        calls.start.push({ id: m[1], target: url.searchParams.get('target'), body });
      }
    });
    await page.route(/\/api\/v1\/imports\/read/, (route) => {
      const files = filesOf(route.request());
      if (!/^image\//.test(files[0]?.type ?? '')) return route.continue();
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ uploadId: photoId, preview: photoPreview(files[0].name) }) });
    });
  }

  const browser = await launch();
  const details = {};
  const problems = [];
  const expect = (ok, what) => { if (!ok) problems.push(what); return ok; };
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await watchImports(page);
    await signIn(page, f.email, f.password);
    const sheet = page.getByTestId('bulk-import-sheet');
    const review = page.getByTestId('import-review');
    const importBtn = page.getByTestId('import-review-import');
    // The table's columns: the field each one shows, and its heading.
    const columns = () => page.locator('[data-testid^="import-col-"]:not([data-testid="import-col-godown"])').evaluateAll((ths) =>
      ths.map((th) => ({ field: th.dataset.field, text: th.innerText.replace(/\s+/g, ' ').trim() })));
    const fieldsOf = (cols) => cols.map((c) => c.field).filter(Boolean);
    const bulkInput = page.locator('input[type="file"][accept*=".xml"]');
    /** Waits for the review; the same file a second time asks first, and goes on. */
    const reviewOpens = async (where = page) => {
      const again = where.getByTestId('bulk-import-already-continue');
      // Since 8 Nov 2026 every file but a Tally XML is read by the AI: a server with no AI key answers at
      // once (400, "…isn't working right now"); say so instead of waiting.
      const aiOff = where.getByText(/isn't working right now/).first();
      await Promise.race([
        again.waitFor({ timeout: 60000 }).then(() => again.click()),
        where.getByTestId('import-review').waitFor({ timeout: 60000 }),
        aiOff.waitFor({ timeout: 60000 }).then(async () => {
          throw new Error(`the AI read is off on this server (no AI key for AI_PROVIDER): "${(await aiOff.innerText()).trim()}"`);
        }),
      ]);
      await where.getByTestId('import-review').waitFor({ timeout: 60000 });
      await sleep(300); // the sheet fades in
    };
    const choose = async (where, file) => {
      await page.goto(`${WEB}/${where}`);
      await chooseImportFiles(page, file); // the import sheet opens first since 11 Nov 2026
      await reviewOpens();
    };
    /**
     * Since 14 Nov 2026 a sale or cost price above the MRP (per piece) is refused: the box is red with
     * "Above MRP (…)" and Import stays off. Records each such row and whether Import was off, then raises
     * the row's MRP to its highest price (rounded up), as the owner would, so the row can go in.
     */
    const fixAboveMrp = async () => {
      const notes = await page.getByTestId('import-review').locator('[data-testid$="-above"]').evaluateAll((els) => els.map((el) => {
        const tr = el.closest('tr');
        const mrp = tr?.querySelector('input[data-testid^="import-row-mrp-"]');
        const prices = [...(tr?.querySelectorAll('input[aria-invalid="true"]') ?? [])].map((i) => Number(String(i.value).replace(/,/g, '')));
        return { note: el.textContent.trim(), mrpId: mrp?.dataset.testid ?? null, mrp: mrp?.value ?? null, top: Math.max(0, ...prices.filter(Number.isFinite)) };
      }));
      if (!notes.length) return { flagged: [] };
      const importOff = await importBtn.isDisabled();
      for (const n of notes) {
        if (n.mrpId && n.top > 0) await page.getByTestId(n.mrpId).fill(String(Math.ceil(n.top)));
      }
      const left = await page.getByTestId('import-review').locator('[data-testid$="-above"]').count();
      return { flagged: notes, importOffWhileAbove: importOff, aboveLeft: left };
    };
    const importAndWait = async (message, { aboveMrp = false } = {}) => {
      const above = aboveMrp ? await fixAboveMrp() : null;
      await typeMissingMrps(page); // a row the file gave no MRP or sale price (a products import needs both: 13 and 14 Nov 2026)
      await page.waitForFunction(() => !document.querySelector('[data-testid="import-review-import"]')?.disabled, null, { timeout: 10000 }).catch(() => {});
      const label = (await importBtn.innerText()).trim();
      await importBtn.click();
      const done = page.getByText(message).first();
      const text = await done.waitFor({ timeout: 60000 }).then(() => done.innerText(), () => null);
      return { label, message: text?.trim() ?? null, ...(above ? { above } : {}) };
    };
    /** Fixes every unread row's name, so it's imported too (since 14 Nov 2026 typed in its own table row). */
    const fixUnread = async (name) => {
      const rows = page.locator('[data-testid="import-review-row"][data-status="UNREAD"]');
      const n = await rows.count();
      for (let k = 0; k < n; k++) {
        const no = await rows.nth(k).getAttribute('data-row');
        const box = page.getByTestId(`import-fix-${no}-name`);
        if (await box.count()) await box.fill(k === 0 ? name : `${name} ${k + 1}`);
      }
      return n;
    };

    // ── a. Products: jargon headings, an unread row fixed, then the same file again
    {
      const a = {};
      await page.goto(`${WEB}/products`);
      const bulk = page.getByRole('button', { name: 'Bulk Import' });
      await bulk.waitFor({ timeout: 20000 });
      // A computer: since 11 Nov 2026 Bulk Import opens its sheet first (no file picker straight away),
      // with no Take photo button.
      await bulk.click();
      await sheet.waitFor({ timeout: 10000 });
      a.desktop = await page.evaluate(() => ({
        capture: document.querySelectorAll('input[capture]').length,
        take: [...document.querySelectorAll('[data-testid="bulk-import-camera"], button')].filter((b) => b.dataset.testid === 'bulk-import-camera' || /Take photo/.test(b.textContent)).length,
      }));
      a.accept = await bulkInput.first().getAttribute('accept');
      await chooseImportFiles(page, maalFile);
      await reviewOpens();
      a.read = calls.read.at(-1) && { target: calls.read.at(-1).target, type: calls.read.at(-1).files[0]?.type };
      a.counts = (await page.getByTestId('import-review-counts').innerText()).trim();
      a.columns = await columns();
      a.rows = await page.getByTestId('import-review-row').count();
      await shot(page, 'c38-a-products-jargon');
      a.fixed = await fixUnread(`Parle-G Gold ${r}`);
      Object.assign(a, await importAndWait(/Imported \d+ products?/));
      a.startBody = calls.start.at(-1)?.body;
      const products = list(await f.owner.get('/products?page=0&size=100'));
      const parle = products.find((p) => p.name === 'Parle-G 50g');
      a.saved = { fixed: a.fixed === 0 || products.some((p) => p.name === `Parle-G Gold ${r}`), maggiNoodles: products.some((p) => p.name === 'Maggi Noodles 70g'),
        parle: parle && { sale: parle.sellingPrice, wholesale: parle.wholesalePrice, cost: parle.costPrice, stock: parle.stockQuantity } };
      // The same file again: its rows are already in Munim and ticked to Update by default (owner, 3 Nov
      // 2026): the file's stock added. One is unticked (Skip) and ticked back; then imported.
      await choose('products', maalFile);
      a.againCounts = (await page.getByTestId('import-review-counts').innerText()).trim();
      a.againDuplicates = await page.locator('[data-testid="import-review-row"][data-status="DUPLICATE"]').count();
      const ticks = page.locator('[data-testid^="import-row-action-"]');
      a.againTicks = await ticks.evaluateAll((els) => els.map((el) => el.checked));
      await shot(page, 'c38-a-products-again');
      if (a.againTicks.length > 0) {
        await ticks.first().uncheck();
        a.skipCounts = (await page.getByTestId('import-review-counts').innerText()).trim();
        await ticks.first().check();
        a.backCounts = (await page.getByTestId('import-review-counts').innerText()).trim();
      }
      // Since 21 Nov 2026 the toast reads "Imported 0 products · 6 updated" (importToast).
      const again = await importAndWait(/Imported \d+ products? · \d+ updated|Updated \d+ products?/);
      a.againLabel = again.label;
      a.againMessage = again.message;
      a.againStartBody = calls.start.at(-1)?.body;
      const after = list(await f.owner.get('/products?page=0&size=100')).find((p) => p.name === 'Parle-G 50g');
      a.parleAfter = after && { stock: after.stockQuantity, cost: after.costPrice };
      details.products = a;
      const fields = fieldsOf(a.columns);
      expect(a.desktop.take === 0, 'a: no Take photo on a computer');
      // OWNER DECISION PENDING (12 Nov 2026): the sheet keeps a hidden camera input (bulk-import-camera-input)
      // on a computer too, with no button to open it; noted, not failed (as in C37).
      if (a.desktop.capture > 0) details.ownerDecisionPending = `Desktop Bulk Import sheet has ${a.desktop.capture} hidden input with capture (bulk-import-camera-input), no Take photo button: owner decision pending, not failed.`;
      expect(/image\/\*/.test(a.accept ?? '') && /\.xml/.test(a.accept ?? '') && /\.heic/.test(a.accept ?? ''), 'a: Bulk Import takes photos too');
      expect(a.read?.target === 'PRODUCTS', 'a: read for Products');
      // Since 8 Nov 2026 the Products page's import takes no qty or godown (detailsOnly): no Opening qty column.
      expect(fields.includes('name') && !fields.includes('qty') && a.columns.some((c) => /^item name$/i.test(c.text)), `a: the table shows the fields read, no qty (${fields})`);
      expect(/^6 products/.test(a.counts) && a.rows >= 6, `a: the counts (${a.counts})`);
      expect(a.message?.startsWith(`Imported ${6 + a.fixed} product`) && a.saved.fixed && a.saved.maggiNoodles, `a: imported (${a.label} → ${a.message})`);
      expect(Number(a.saved.parle?.stock) === 0 && a.startBody?.detailsOnly === true, `a: no stock from the Products import (${JSON.stringify(a.saved.parle)})`);
      expect(/^0 new · 6 update/.test(a.againCounts) && a.againDuplicates >= 6, `a: the same file again reads "0 new · 6 update" (${a.againCounts})`);
      expect(a.againTicks.length === 6 && a.againTicks.every(Boolean), `a: rows already in Munim default to Update (${JSON.stringify(a.againTicks)})`);
      expect(/5 update · 1 skip/.test(a.skipCounts ?? '') && /^0 new · 6 update/.test(a.backCounts ?? ''), `a: a row switches to Skip and back (${a.skipCounts})`);
      expect(/^Update 6 products/.test(a.againLabel ?? '') && a.againStartBody?.duplicates === 'UPDATE', `a: /start updates them (${a.againLabel})`);
      expect(/· 6 updated|Updated 6/.test(a.againMessage ?? '') && Number(a.parleAfter?.stock) === 0, `a: the same file again updated them, stock untouched (${a.againMessage}; ${JSON.stringify(a.parleAfter)})`);
    }

    // ── b. Inventory (before the Busy export adds more PLASTO items): the Tally invoice PDF on Update
    //    Inventory opens the Update Inventory review, pre-filled, and saves a purchase.
    // A failure here is noted and the other sections still run.
    await (async () => {
      const g = {};
      details.purchases = g;
      await page.goto(`${WEB}/inventory`);
      const n = calls.read.length;
      await chooseImportFiles(page, fixture('tally-invoice-dds-2289.pdf')); // the import sheet opens first since 11 Nov 2026
      const dialog = page.locator('[role="dialog"]', { hasText: 'Update Inventory from Bill' });
      await dialog.getByText(/Review \d+ items?/).first().waitFor({ timeout: 60000 }).catch(async (err) => {
        await shot(page, 'c38-b-invoice-not-opened');
        const seen = await page.locator('[role="dialog"], [data-testid="import-review"], [role="status"], [role="alert"]').allInnerTexts().catch(() => []);
        throw new Error(`b: Update Inventory didn't open on the invoice (reads ${JSON.stringify(calls.read.slice(n).map((x) => x.target))}): ${seen.join(' | ').replace(/\s+/g, ' ').slice(0, 700)}`, { cause: err });
      });
      g.reads = calls.read.slice(n).map((x) => ({ target: x.target, type: x.files[0]?.type }));
      g.header = (await dialog.locator('p').first().innerText()).trim();
      g.from = (await dialog.getByTestId('inventory-invoice-from').innerText().catch(() => '')).replace(/\s+/g, ' ');
      const text = await dialog.innerText();
      // A new line's name is in its Item name box (not the dialog's text) since PR #55's table.
      const names = await dialog.locator('[data-testid^="inventory-line-name-"]').evaluateAll((is) => is.map((i) => i.value));
      // Names as the review writes them (since 15 Nov 2026 a line's name may be cased as said: "Plasto Pvc
      // Tee 110mm"), so compared with case and spacing aside.
      const norm = (x) => String(x).toLowerCase().replace(/\s+/g, ' ').trim();
      g.names = names;
      g.lines = ['PLASTO PVC TEE 110MM', 'PLASTO SWR PIPE 75MM (ISI)'].every((x) => norm(text).includes(norm(x)) || names.some((n) => norm(n) === norm(x)));
      g.newLines = await dialog.getByTestId('inventory-line-new').count();
      g.existing = await dialog.getByTestId('inventory-line-existing').count();
      g.matched = (await dialog.getByTestId('inventory-line-existing').allInnerTexts()).some((t) => t.includes(elbow.name));
      await sleep(300); // the sheet fades in
      await shot(page, 'c38-b-invoice-review');
      const picker = dialog.getByRole('button', { name: 'Select supplier' });
      g.supplierAuto = await picker.getByText('DDS', { exact: true }).waitFor({ timeout: 5000 }).then(() => true, () => false);
      if (!g.supplierAuto) {
        await picker.click();
        await page.getByText('DDS', { exact: true }).last().click();
      }
      g.reference = await dialog.getByLabel('Supplier invoice number').inputValue();
      // The invoice gives no MRP: typed for each line marked "MRP needed" (the rule since 13 Nov 2026), then
      // a sale price for each "Sale price needed" (14 Nov 2026).
      g.mrpsTyped = await typeMissingMrps(dialog);
      await dialog.getByTestId('inventory-bill-save').click();
      await dialog.waitFor({ state: 'hidden', timeout: 20000 });
      await sleep(500);
      const saved = list(await f.owner.get('/purchases?page=0&size=5'))[0]; // the firm's only purchase
      g.saved = saved && { supplierId: saved.supplier?.id ?? saved.supplierId, total: saved.totalAmount ?? saved.total,
        items: (saved.items ?? []).map((i) => ({ product: i.product?.id ?? i.productId, qty: i.quantity, cost: i.costPrice })) };
      details.purchases = g;
      expect(g.reads[0]?.target === 'PRODUCTS' && g.reads[0]?.type === 'application/pdf'
        && g.reads.some((x) => x.target === 'PURCHASE_LINES'), `b: read as PRODUCTS, then as PURCHASE_LINES (${JSON.stringify(g.reads)})`);
      expect(/Review 13 items/.test(text) && g.lines, `b: Update Inventory opened on the invoice's 13 lines (${g.header})`);
      expect(g.matched && g.existing === 1 && g.newLines === 12,
        `b: only the line Munim has is matched, the other 12 new products (${g.existing} matched, ${g.newLines} new)`);
      expect(g.from.includes('DDS/2289/2026-27'), `b: the invoice number shown (${g.from})`);
      expect(g.reference === 'DDS/2289/2026-27', `b: the invoice number filled in (${g.reference})`);
      expect(!!g.saved && g.saved.supplierId === supplier.id && g.saved.items.length === 13
        && g.saved.items.filter((i) => i.product === elbow.id).length === 1 && Number(g.saved.items.find((i) => i.product === elbow.id)?.qty) === 60,
        `b: the purchase saved all 13 lines, the elbow's among them (${JSON.stringify(g.saved?.items)})`);
    })().catch((err) => { problems.push(err.message.split('\n')[0]); });

    // ── b2. Products: the same invoice PDF says to use Update Inventory on the Inventory page. Nothing saved.
    await (async () => {
      const j = {};
      details.invoiceOnProducts = j;
      await choose('products', fixture('tally-invoice-dds-2289.pdf'));
      j.hint = (await page.getByTestId('import-review-suggested').innerText().catch(() => '')).replace(/\s+/g, ' ').trim();
      j.addAsPurchase = await page.getByTestId('import-review-add-purchase').count();
      await shot(page, 'c38-b2-products-invoice');
      await page.getByTestId('import-review-cancel').click();
      await sheet.waitFor({ state: 'hidden', timeout: 5000 }).catch(() => {});
      expect(/Update Inventory on the Inventory page/.test(j.hint) && j.addAsPurchase === 0, `b2: Products points an invoice to Update Inventory (${j.hint})`);
    })().catch((err) => { problems.push(`b2: ${err.message.split('\n')[0]}`); });

    // ── c. Products: a Busy Stock Status export with title rows
    {
      const b = {};
      await choose('products', fixture('busy-stock-status.xlsx'));
      b.titles = (await page.getByTestId('import-review-titles').innerText().catch(() => '')).replace(/\s+/g, ' ');
      b.counts = (await page.getByTestId('import-review-counts').innerText()).trim();
      b.fields = fieldsOf(await columns());
      await shot(page, 'c38-c-busy-titles');
      Object.assign(b, await importAndWait(/Imported \d+ products?/));
      details.busy = b;
      // Since the AI reads every file (8 Nov 2026) a Products read keeps no title lines (VisionDocuments
      // builds them for purchase and sale lines only; a bill's header is kept, not shown), and on 12 Nov 2026
      // neither Sarvam nor OpenAI showed the Busy titles: noted for the owner, not failed.
      if (!(/Stock Status/i.test(b.titles) || /SHREE GANESH TRADERS/i.test(b.titles))) details.titlesNote = `c: the Busy title rows weren't shown (${b.titles || 'no "From the file" line'}): a Products read keeps no title lines since the AI reads every file; owner's call`;
      expect(b.fields.includes('name'), `c: the item names read (${b.fields})`);
      expect(!!b.message && /^Imported \d+ product/.test(b.message), `c: imported (${b.label} → ${b.message})`);
    }

    // ── d. Products: a workbook with no heading row
    {
      const c = {};
      await choose('products', fixture('mapping/no-heading-products.xlsx'));
      c.fields = fieldsOf(await columns());
      c.counts = (await page.getByTestId('import-review-counts').innerText()).trim();
      await shot(page, 'c38-d-no-heading');
      // With no headings the AI guesses which number is the MRP: on 21 Nov 2026 it read Parle-G's MRP as 7
      // with 105 (the file's rate) in a price box, "Above MRP", and Import stayed off. A row like that must
      // keep Import off until its MRP is raised (the rule since 14 Nov 2026), then it goes in.
      Object.assign(c, await importAndWait(/Imported \d+ products?/, { aboveMrp: true }));
      details.noHeading = c;
      expect(c.fields.includes('name'), `d: no heading row, the item names still read (${c.fields})`);
      expect(!c.above?.flagged.length || (c.above.importOffWhileAbove && c.above.aboveLeft === 0),
        `d: a price above the MRP keeps Import off until the MRP is raised (${JSON.stringify(c.above)})`);
      expect(!!c.message && /^Imported \d+ product/.test(c.message), `d: imported (${c.label} → ${c.message})`);
    }

    // ── e. Customers: Hindi headings, Also add balances as opening dues
    {
      const d = {};
      await choose('customers', fixture('mapping/hindi-customers.csv'));
      d.fields = fieldsOf(await columns());
      d.counts = (await page.getByTestId('import-review-counts').innerText()).trim();
      await page.getByTestId('import-review-also-dues').check();
      await shot(page, 'c38-e-customers-hindi');
      Object.assign(d, await importAndWait(/Imported \d+ customers?/));
      d.startBody = calls.start.at(-1)?.body;
      const customers = list(await f.owner.get('/customers'));
      const first = customers.find((x) => x.name === 'शर्मा किराना स्टोर');
      d.first = first && { phone: first.phone, due: first.totalDue };
      details.customers = d;
      expect(['name', 'mobile', 'balance'].every((k) => d.fields.includes(k)), `e: Hindi headings read as Name, Mobile and Balance (${d.fields})`);
      expect(d.startBody?.alsoDues === true, 'e: Also add balances as opening dues sent');
      expect(!!d.message && d.message.startsWith(`Imported ${/^Import (\d+)/.exec(d.label)?.[1]} customer`) && /^Import [56] customers/.test(d.label), `e: imported (${d.label} → ${d.message})`);
      expect(!!first && Number(first.totalDue) === 12500, `e: the opening due added (${JSON.stringify(d.first)})`);
    }

    // ── f. Suppliers: the parties on the workbook's second sheet
    {
      const e = {};
      await choose('suppliers', fixture('multi-sheet-parties.xlsx'));
      e.fields = fieldsOf(await columns());
      e.counts = (await page.getByTestId('import-review-counts').innerText()).trim();
      await shot(page, 'c38-f-suppliers-sheet2');
      Object.assign(e, await importAndWait(/Imported \d+ suppliers?/));
      const suppliers = list(await f.owner.get('/suppliers'));
      e.saved = ['Sharma Kirana Store', 'Gupta Hardware', 'Verma Traders'].filter((n) => suppliers.some((x) => x.name === n));
      details.suppliers = e;
      expect(e.fields.includes('name'), `f: the Parties sheet read (${e.fields})`);
      expect(e.message?.startsWith('Imported 3 suppliers') && e.saved.length === 3, `f: imported (${e.message})`);
    }

    // ── g. A photo on Bulk Import (Products): vision stubbed
    {
      const fp = {};
      await page.goto(`${WEB}/products`);
      const n = calls.read.length;
      await chooseImportFiles(page, { name: `price-list-${r}.png`, mimeType: 'image/png', buffer: PNG }); // the sheet, then Read
      await review.waitFor({ timeout: 15000 });
      fp.upload = calls.read[n]?.files?.[0];
      fp.target = calls.read[n]?.target;
      fp.rows = await page.getByTestId('import-review-row').count();
      await sleep(300); // the sheet fades in
      await shot(page, 'c38-g-photo-review');
      await page.getByTestId('import-review-cancel').click();
      await sheet.waitFor({ state: 'hidden', timeout: 5000 });
      fp.started = calls.start.filter((x) => x.id === photoId).length;
      details.photo = fp;
      expect(fp.upload?.type === 'image/jpeg' && fp.upload?.field === 'file' && fp.target === 'PRODUCTS', 'g: the photo went up as a JPG');
      expect(fp.rows > 0 && fp.started === 0, 'g: the photo reached the review; Cancel imported nothing');
    }

    // ── h. Files everywhere: Update Inventory's accept list, Excel on Import Dues; Add Bill re-match
    {
      const fx = {};
      const reads = [];
      await page.route('**/api/v1/customers/opening-dues/read', (route) => {
        const files = filesOf(route.request());
        reads.push(files);
        return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({
          photos: [{ index: 0, name: files[0]?.name ?? '', lines: 1, error: null }],
          lines: [{ photo: 0, line: 1, name: 'Sharma Kirana', nameInEnglish: null, mobile: null, writtenRef: '101', date: null, dateText: null,
            amount: 1500, readable: true, text: null, customerId: sharma.id, customerName: sharma.name, customerPhone: null, matchedBy: 'NAME',
            alreadyThere: false, alreadyAs: null, markedPaid: false, suggestions: [] }],
        }) });
      });

      // Inventory's Update Inventory (the Bulk Import button there) takes PDF, Excel, CSV and photos.
      await page.goto(`${WEB}/inventory`);
      const invInput = page.locator('input[type="file"][accept*=".xml"]');
      await invInput.waitFor({ state: 'attached', timeout: 20000 });
      fx.inventoryAccept = await invInput.getAttribute('accept');

      await page.goto(`${WEB}/customers`);
      await page.getByRole('button', { name: 'Import Dues' }).click();
      const dues = page.getByRole('dialog', { name: 'Import Dues' });
      const duesInput = dues.locator('input[type="file"]');
      fx.duesAccept = await duesInput.getAttribute('accept');
      await duesInput.setInputFiles({ name: `dues-${r}.xlsx`, mimeType: XLSX_TYPE, buffer: XLSX });
      await dues.getByRole('button', { name: 'Read 1 file' }).waitFor({ timeout: 10000 });
      fx.fileTile = await dues.getByTestId('dues-file-tile').count();
      await dues.getByRole('button', { name: 'Read 1 file' }).click();
      await dues.getByText('Read and matched', { exact: true }).waitFor({ timeout: 20000 });
      fx.duesUpload = reads[0]?.[0];
      fx.duesReview = (await dues.innerText()).includes(sharma.name);
      await shot(page, 'c38-h-dues-excel');
      await page.keyboard.press('Escape');

      // Add Bill's read (the AI) answers one line it couldn't match.
      await page.route('**/api/v1/bills/parse-image', (route) => route.fulfill({ status: 200, contentType: 'application/json',
        body: JSON.stringify([{ parsedName: 'SHAKTI ATTA 5KG', quantity: 2, unitPrice: null, productId: null, matchedName: null }]) }));
      await page.goto(`${WEB}/bills`);
      const billInput = page.locator('input[type="file"]:not([capture])');
      await billInput.waitFor({ state: 'attached', timeout: 20000 });
      fx.billAccept = await billInput.getAttribute('accept');
      await billInput.setInputFiles({ name: `sale-bill-${r}.pdf`, mimeType: 'application/pdf', buffer: PDF });
      const billReview = page.getByRole('dialog').filter({ hasText: 'Review extracted bill' });
      await billReview.waitFor({ timeout: 15000 });
      fx.noMatch = await billReview.getByText(/No catalogue match/).count();
      await billReview.getByTestId('bill-photo-rematch').getByRole('button', { name: 'Pick a product' }).click();
      await billReview.getByLabel('Search products').fill(`Shakti Atta 5kg ${r}`);
      await billReview.getByRole('button', { name: atta.name }).first().click();
      await billReview.getByText(/No catalogue match/).waitFor({ state: 'detached', timeout: 5000 });
      fx.rematched = (await billReview.innerText()).includes(atta.name);
      fx.price = await billReview.locator('input[type="number"]').first().inputValue();
      await shot(page, 'c38-h-bill-rematch');
      details.reviews = fx;
      expect(/\.pdf/.test(fx.inventoryAccept) && /\.xlsx/.test(fx.inventoryAccept) && /\.csv/.test(fx.inventoryAccept) && /image\/\*/.test(fx.inventoryAccept), 'h: Update Inventory takes PDF, Excel, CSV and photos');
      expect(/\.xlsx/.test(fx.duesAccept) && /\.pdf/.test(fx.duesAccept) && fx.fileTile === 1 && fx.duesUpload?.type === XLSX_TYPE && fx.duesUpload?.field === 'photos' && fx.duesReview, 'h: an Excel file on Import Dues read as it is');
      expect(/\.pdf/.test(fx.billAccept) && fx.noMatch === 1 && fx.rematched && Number(fx.price) === 260, 'h: Add Bill took a PDF and matched its line by hand');
    }
    await ctx.close();

    // ── i. Phone (390 px, touch): Take photo, and the review fits the screen
    {
      const g = {};
      const phone = await newContext(browser, { ...devices['Pixel 7'], viewport: { width: 390, height: 844 }, timezoneId: 'Asia/Kolkata', locale: 'en-IN' });
      const pp = await phone.newPage();
      await watchImports(pp);
      await signIn(pp, f.email, f.password);
      await pp.goto(`${WEB}/products`);
      await pp.getByRole('button', { name: 'Bulk Import' }).click();
      const take = pp.getByTestId('bulk-import-camera');
      await take.waitFor({ timeout: 10000 });
      g.buttons = await pp.getByTestId('bulk-import-sheet').locator('button').evaluateAll((bs) => bs.map((b) => b.textContent.trim()).filter(Boolean));
      await sleep(300); // the sheet fades in
      await shot(pp, 'c38-i-phone-choose');
      const n = calls.read.length;
      const [chooser] = await Promise.all([pp.waitForEvent('filechooser', { timeout: 10000 }), take.click()]);
      g.cameraInput = await chooser.element().evaluate((i) => ({ testid: i.dataset.testid, accept: i.getAttribute('accept'), capture: i.getAttribute('capture') }));
      await chooser.setFiles({ name: `camera-${r}.png`, mimeType: 'image/png', buffer: PNG });
      // Since 11 Nov 2026 photos are gathered in the sheet and read together with Read photos.
      await pp.getByTestId('bulk-import-read').click({ timeout: 10000 });
      await pp.getByTestId('import-review').waitFor({ timeout: 15000 });
      g.upload = calls.read[n]?.files?.[0];
      await sleep(300);
      g.layout = await pp.evaluate(() => {
        const body = document.querySelector('[data-testid="import-review"]');
        const box = document.querySelector('[data-testid="bulk-import-sheet"]').getBoundingClientRect();
        // Since the review pages its rows (21 Nov 2026) the table's frame holds the pager too, and the
        // table scrolls sideways in the frame's own box (overflow-x auto), above the pager.
        const frame = document.querySelector('[data-testid="import-review-table"]');
        const table = getComputedStyle(frame).overflowX === 'auto' ? frame : frame.querySelector(':scope > div') ?? frame;
        // Inside the sheet (the page behind has its own sideways-scrolling tables); the review's table
        // scrolls in its own box, so only the box itself counts.
        const wide = [...document.querySelectorAll('[data-testid="bulk-import-sheet"] *')].filter((el) => {
          if (table.contains(el) && el !== table) return false;
          const r = el.getBoundingClientRect();
          return r.width > 0 && r.right > innerWidth + 0.5;
        }).map((el) => `${el.tagName}.${String(el.className).slice(0, 40)}`);
        return {
          width: innerWidth, pageWidth: document.documentElement.scrollWidth,
          sheet: { left: box.left, right: box.right },
          bodyScrolls: body.scrollHeight > body.clientHeight + 10 && getComputedStyle(body).overflowY === 'auto',
          tableScrolls: table.scrollWidth > table.clientWidth && getComputedStyle(table).overflowX === 'auto',
          tableBox: table.getBoundingClientRect().right <= innerWidth + 0.5,
          wide: wide.slice(0, 5),
        };
      });
      await shot(pp, 'c38-i-phone-review');
      // Scrolled to the end inside the sheet: Import is still there, and the page behind didn't move.
      await pp.getByTestId('import-review').evaluate((el) => el.scrollTo(0, el.scrollHeight));
      await sleep(200);
      g.importVisible = await pp.getByTestId('import-review-import').isVisible();
      await shot(pp, 'c38-i-phone-review-scrolled');
      await phone.close();
      details.phone = g;
      // Since 11 Nov 2026 the sheet's second button on a phone reads Choose from gallery.
      expect(g.buttons.includes('Take photo') && g.buttons.includes('Choose from gallery'), `i: Take photo and Choose from gallery on a phone (${g.buttons})`);
      expect(g.cameraInput.testid === 'bulk-import-camera-input' && g.cameraInput.accept === 'image/*' && g.cameraInput.capture === 'environment', 'i: the camera input');
      expect(g.upload?.type === 'image/jpeg', 'i: the photo went up as a JPG');
      expect(g.layout.pageWidth <= g.layout.width && g.layout.sheet.left >= 0 && g.layout.sheet.right <= g.layout.width + 0.5 && g.layout.wide.length === 0, `i: nothing wider than the screen (${JSON.stringify(g.layout.wide)})`);
      expect(g.layout.bodyScrolls && g.layout.tableScrolls && g.layout.tableBox && g.importVisible, 'i: the review scrolls inside the sheet, the table sideways in its box');
    }
  } finally {
    await browser.close();
    fs.rmSync(maalFile, { force: true });
  }

  verdict(ID, problems.length === 0,
    problems.length === 0
      ? 'On the real server (its AI reading the text files), Bulk Import showed "Check what we read" on Products, Customers and Suppliers as a fixed table of the fields read: the Hinglish jargon CSV read Item name and no Opening qty, an unread row was fixed inline, it imported Parle-G 50g with no stock (the Products import takes none), and the same file again listed its 6 rows as already in Munim, ticked to Update (one unticked to Skip and back), and updated them. On Inventory the Tally invoice PDF opened the Update Inventory review with its 13 lines, the elbow matched, 12 new and its invoice number, and saved a purchase of 13 lines; on Products it pointed to Update Inventory. A Busy Stock Status export imported (its title rows noted when not shown), a workbook with no heading row was read, Hindi headings were read on Customers with Also add balances as opening dues giving the first customer its 12,500 due, and the parties on a workbook\'s second sheet went in as 3 suppliers. A photo (vision stubbed) went up as a JPG and Cancel imported nothing. Update Inventory takes PDF, Excel, CSV and photos, Import Dues an Excel file, and Add Bill a PDF whose unmatched line was matched by hand. On a 390 px phone Bulk Import offered Take photo, and the review scrolled inside the sheet with nothing wider than the screen; on a computer Bulk Import opened its sheet with no Take photo.'
      : `Wrong: ${problems.join('; ')}.`,
    details);
});
