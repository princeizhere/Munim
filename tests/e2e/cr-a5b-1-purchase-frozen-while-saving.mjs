// CR-A5b-1: while a new purchase was saving, only Save and Cancel were disabled. A quantity changed from
// 1 to 5 during the save showed 5, but the request held 1, and the form closed on success: 1 unit was
// recorded and the correction was lost.
//
// Since 8 Nov 2026 the Purchases page is gone: a purchase is saved from Inventory's Update Inventory
// review. The bill's read (/imports/read, the AI) is stubbed with one line of the firm's oil, as C7 and
// C37 stub reading; the save goes to the real server.
// Correct behaviour asserted: while Save purchase is on its way the line's quantity can't be changed.
import {
  WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep,
} from './lib.mjs';

const ID = 'CR-A5b-1';

await run(ID, async () => {
  const f = await createFirm('cra5b1');
  const oil = await createProduct(f.owner, 'Mustard Oil A5b1', 100, 10, { mrp: 120 }); // an MRP: a bill's products need one (13 Nov 2026)
  const sup = await f.owner.post('/suppliers', { name: 'Gupta Traders A5b1', phone: '9' + String(Math.floor(Math.random() * 1e9)).padStart(9, '0') });

  // One invoice line, already matched to the oil, as the reader would answer it.
  const preview = {
    target: 'PURCHASE_LINES', suggestedTarget: 'PURCHASE_LINES', fileName: 'bill-a5b1.pdf', format: 'PDF', kind: 'TEXT',
    docKind: 'INVOICE', pages: 1, pagesRead: 1, fields: [],
    mapping: { target: 'PURCHASE_LINES', table: 0, headerRow: 0, headerRows: 1, firstRow: 1, endRow: 1, columns: [],
      confidence: 0.9, level: 'OK', source: 'VISION', signature: null, titles: [], missing: [] },
    headingsSeen: [], titles: [], header: null,
    rows: [{ row: 0, page: 0, status: 'OK', values: { name: oil.name, qty: 1, rate: 100 }, raw: [oil.name, '1', '100'],
      notes: [], match: { id: oil.id, name: oil.name } }],
    counts: { rows: 1, ok: 1, check: 0, unread: 0, skippedTotal: 0, duplicate: 0, withBalance: 0 },
    canImport: true, notes: [],
  };

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await page.route(/\/api\/v1\/imports\/read/, (route) => route.fulfill({
      status: 200, contentType: 'application/json',
      body: JSON.stringify({ uploadId: '00000000-0000-4000-8000-00000000a5b1', preview }),
    }));
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/inventory`);
    const input = page.locator('input[type="file"][accept*=".xml"]');
    await input.waitFor({ state: 'attached', timeout: 20000 });
    // Since 11 Nov 2026 a file is taken only while the import sheet is open (Update Inventory opens it).
    await page.getByRole('button', { name: 'Update Inventory' }).click();
    await page.getByTestId('bulk-import-sheet').waitFor({ timeout: 10000 });
    await input.setInputFiles({ name: 'bill-a5b1.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4\n%%EOF\n') });
    const dialog = page.locator('[role="dialog"]', { hasText: 'Update Inventory from Bill' });
    await dialog.getByText(/Review 1 item/).first().waitFor({ timeout: 20000 });
    await dialog.getByRole('button', { name: 'Select supplier' }).click();
    await page.getByText(sup.name, { exact: true }).last().click();
    const wh = dialog.getByTestId('inventory-bill-godown');
    if (await wh.count()) { await wh.getByRole('button').click(); await page.getByRole('option', { name: /\(main\)/ }).click(); }
    const qty = dialog.getByLabel('Pieces, row 1');
    await qty.fill('1');
    const qtyBox = await qty.elementHandle();
    const saveBtn = dialog.getByTestId('inventory-bill-save');

    // Hold the save while the quantity is corrected.
    let release;
    const held = new Promise((r) => { release = r; });
    let sent = false;
    await page.route('**/api/v1/purchases', async (route) => {
      if (route.request().method() !== 'POST') return route.continue();
      sent = true;
      await held;
      await route.continue();
    });
    await saveBtn.click();
    for (let i = 0; i < 50 && !sent; i++) await sleep(100);
    const editableWhileSaving = await qtyBox.isEditable();
    let corrected = false;
    try { await qtyBox.fill('5', { timeout: 1500 }); corrected = true; } catch { /* frozen */ }
    const shownWhileSaving = await qtyBox.inputValue().catch(() => null);
    await shot(page, 'cr-a5b-1-purchase-frozen-while-saving');
    const [resp] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith('/api/v1/purchases') && r.request().method() === 'POST'),
      (async () => release())(),
    ]);
    const saved = await resp.json();
    const savedQty = Number(saved.items?.[0]?.quantity);
    await sleep(500);

    const correct = sent && !editableWhileSaving && !corrected && savedQty === 1;
    verdict(ID, correct,
      correct
        ? 'While the purchase saved from Update Inventory, its quantity could not be changed; 1 unit saved as sent.'
        : `During the save the quantity ${corrected ? `was changed to ${shownWhileSaving} on screen` : 'was editable'}, but the purchase saved ${savedQty} unit(s).`,
      { sent, editableWhileSaving, corrected, shownWhileSaving, status: resp.status(), savedQty });
  } finally {
    await browser.close();
  }
});
