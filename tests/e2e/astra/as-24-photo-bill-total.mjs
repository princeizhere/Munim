// AS-24: in "Update Inventory from Bill", the confirm step's Total cost and Amount due add
// up every scanned line, including the ones that will be skipped (no product matched), while
// only validReviewLines are sent (UpdateInventoryFromBillModal.tsx:129 vs 178-186).
//
// The reading (POST /imports/read since 8 Nov 2026; it was /bills/parse-image) is faked with page.route: a matched Maggi line
// (10 x Rs 10 = Rs 100) and an unmatched "Shakti Atta 5kg" line (2 x Rs 100 = Rs 200).
// Continue with the unmatched line left as it is (skipped), pick the supplier, read the
// totals, then pay the Rs 300 the screen shows.
//
// Since 11 Nov 2026 the review is one table with no confirm step, and an unmatched line is a New
// product row: the check unticks it (skipped), picks the supplier, reads the footer's Total, pays it.
//
// Correct behaviour asserted: the footer shows Total Rs. 100.00, paying it leaves Due Rs. 0.00, and
// the purchase sends Rs 100 and saves.
import { WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep } from '../lib.mjs';

const ID = 'AS-24';
// A 1x1 PNG: the modal only checks that the file is an image; the scan answer is faked.
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=', 'base64');

await run(ID, async () => {
  const f = await createFirm('as24');
  const maggi = await createProduct(f.owner, 'Maggi 70g', 14, 10, { mrp: 15 }); // an MRP: a bill's products need one (13 Nov 2026)
  const supplier = await f.owner.post('/suppliers', { name: 'Ramesh Traders' });
  // What the reader answers for the bill (POST /imports/read, faked as in CR-A5b-1): a matched Maggi line
  // (10 x Rs 10) and an unmatched "Shakti Atta 5kg" line (2 x Rs 100).
  const scan = [
    { values: { name: 'MAGGI 70G', qty: 10, rate: 10 }, raw: ['MAGGI 70G', '10', '10'], match: { id: maggi.id, name: 'Maggi 70g' } },
    { values: { name: 'SHAKTI ATTA 5KG', qty: 2, rate: 100 }, raw: ['SHAKTI ATTA 5KG', '2', '100'], match: null },
  ];
  const preview = {
    target: 'PURCHASE_LINES', suggestedTarget: 'PURCHASE_LINES', fileName: 'bill.png', format: 'IMAGE', kind: 'TEXT',
    docKind: 'INVOICE', pages: 1, pagesRead: 1, fields: [],
    mapping: { target: 'PURCHASE_LINES', table: 0, headerRow: 0, headerRows: 1, firstRow: 1, endRow: 2, columns: [],
      confidence: 0.9, level: 'OK', source: 'VISION', signature: null, titles: [], missing: [] },
    headingsSeen: [], titles: [], header: null,
    rows: scan.map((l, i) => ({ row: i, page: 0, status: 'OK', notes: [], ...l })),
    counts: { rows: 2, ok: 2, check: 0, unread: 0, skippedTotal: 0, duplicate: 0, withBalance: 0 },
    canImport: true, notes: [],
  };

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await page.route(/\/api\/v1\/imports\/read/, (route) => route.fulfill({
      status: 200, contentType: 'application/json',
      body: JSON.stringify({ uploadId: '00000000-0000-4000-8000-0000000000a24', preview }),
    }));
    await signIn(page, f.email, f.password);
    // Since 8 Nov 2026 Inventory's Update Inventory is the Bulk Import button: a bill goes on to the
    // "Update Inventory from Bill" review. Since 11 Nov 2026 that review is one table (Row | Item name | …
    // | Cost price) with no confirm step: an unmatched line is a New product row, skipped by unticking it.
    await page.goto(WEB + '/inventory');
    const input = page.locator('input[type="file"][accept*=".xml"]');
    await input.waitFor({ state: 'attached', timeout: 20000 });
    // A file is taken only while the import sheet is open; photos are gathered, then read with Read.
    await page.getByRole('button', { name: 'Update Inventory' }).click();
    await page.getByTestId('bulk-import-sheet').waitFor({ timeout: 10000 });
    await input.setInputFiles({ name: 'bill.png', mimeType: 'image/png', buffer: PNG });
    await page.getByTestId('bulk-import-read').click({ timeout: 10000 });
    const dialog = page.locator('[role="dialog"]', { hasText: 'Update Inventory from Bill' });
    await dialog.getByText(/Review 2 items/).first().waitFor({ timeout: 20000 });
    await dialog.getByLabel('Buy row 2').uncheck();
    const reviewNote = (await dialog.getByTestId('inventory-review-counts').innerText()).trim();

    await dialog.getByRole('button', { name: 'Select supplier' }).click();
    await page.getByText('Ramesh Traders', { exact: true }).last().click();
    const footer = dialog.getByTestId('inventory-review-counts').locator('xpath=..');
    const totalOf = (t) => /Total (Rs\. [\d,.]+)/.exec(t)?.[1] ?? null;
    const linesShown = (await footer.innerText()).replace(/\s+/g, ' ').trim();
    const totalShown = totalOf(linesShown);
    await shot(page, 'as-24a-confirm-totals');

    // Pay what the screen says is owed.
    await dialog.getByLabel('Paid now').fill((totalShown ?? '').replace(/^Rs\.\s*/, '').replace(/,/g, ''));
    await sleep(200);
    const dueShown = /Due (Rs\. [\d,.]+)/.exec((await footer.innerText()).replace(/\s+/g, ' '))?.[1] ?? null;
    const [req] = await Promise.all([
      page.waitForRequest((r) => r.method() === 'POST' && /\/api\/v1\/purchases$/.test(new URL(r.url()).pathname)),
      dialog.getByTestId('inventory-bill-save').click(),
    ]);
    const sent = req.postDataJSON();
    const res = await req.response();
    const status = res.status();
    await sleep(800);
    const errorShown = (await dialog.locator('[role="alert"]').allInnerTexts().catch(() => [])).join(' | ');
    await shot(page, 'as-24b-pay-shown-total');

    const sentTotal = (sent.items ?? []).reduce((t, i) => t + i.quantity * i.costPrice, 0);
    const correct = totalShown === 'Rs. 100.00' && dueShown === 'Rs. 0.00' && sentTotal === 100 && status < 300;
    verdict(ID, correct,
      correct
        ? 'With the unmatched line unticked (skipped), the review counted only the line that is sent: Total Rs 100, and paying it left Rs 0 due; the purchase saved.'
        : `Review footer "${linesShown}" (Total ${totalShown}, Due ${dueShown} after paying it), but the purchase sent ${(sent.items ?? []).map((i) => `${i.quantity} x Rs ${i.costPrice}`).join(', ')} = Rs ${sentTotal}; status ${status} "${errorShown}". Expected Total Rs. 100.00 and Due Rs. 0.00.`,
      { fakedScan: scan, reviewNote, totalShown, dueShown, linesShown, purchaseSent: sent, purchaseStatus: status, errorShown, supplierId: supplier.id });
  } finally {
    await browser.close();
  }
});
