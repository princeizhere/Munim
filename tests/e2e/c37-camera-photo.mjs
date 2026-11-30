// C37: Take photo on the three photo imports (3 Nov 2026): Inventory's Update Inventory, Customers' Import
// Dues and Bills' Add Bill.
//
// On phones and tablets (a touch screen or a coarse pointer) and in Munim's phone apps, each photo picker
// has Take photo next to it: its own hidden <input type="file" accept="image/*" capture="environment">,
// which opens the rear camera. The photo then goes the same way as a chosen one. A computer ignores
// `capture`, so it keeps the single picker. The camera itself can't be driven in a browser: the photo is
// set on the camera's input through the file chooser its button opens, as the camera app would hand it
// over. The readings are stubbed with page.route, as in C7 (Import Dues) and AS-24 / C17 (bill photos).
// Correct behaviour asserted:
//   a. Phone (Pixel 7, touch), Bills: Take photo next to Add Bill; its button opens the camera input
//      (accept image/*, capture environment); its photo is read by POST /bills/parse-image exactly as the
//      same photo from Add Bill (the same multipart field, type and bytes), and both open the review.
//   b. Phone, Inventory's Update Inventory: Take photo and Choose from gallery; the camera's photo is read
//      exactly as the gallery's, and both reach "Review 2 items".
//   c. Phone, Import Dues: Take photo and Choose from gallery; Take photo twice adds two pages (two
//      thumbnails, "Read 2 photos"), and a gallery photo a third; reading sends each one to
//      POST /customers/opening-dues/read, the camera's pages as the gallery's, and the review shows them.
//   d. Phone: the Bills toolbar fits the screen.
//   e. Desktop (1440 px, no touch): no Take photo and no input with `capture` on any of the three; the
//      single pickers are as before (Add Bill, Choose Image, Choose photos).
import { devices } from 'playwright';
import { createCustomer, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, verdict, WEB } from './lib.mjs';

const ID = 'C37';
// A real photo (a 1 x 1 PNG, as C7's): the client turns photos into JPGs before the upload, so both paths
// send the same bytes for the same photo.
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=', 'base64');
const photo = (name) => ({ name, mimeType: 'image/png', buffer: PNG });

/** The parts of a multipart body: field name, file name, type and size of each file. */
function filesOf(req) {
  const type = req.headers()['content-type'] ?? '';
  const boundary = /boundary=(.+)$/.exec(type)?.[1];
  const body = req.postDataBuffer() ?? Buffer.alloc(0);
  if (!boundary) return [];
  const out = [];
  const text = body.toString('latin1');
  for (const part of text.split(`--${boundary}`)) {
    const head = /Content-Disposition: form-data; name="([^"]+)"; filename="([^"]*)"\r\nContent-Type: ([^\r\n]+)\r\n\r\n/i.exec(part);
    if (!head) continue;
    const data = part.slice(head.index + head[0].length).replace(/\r\n$/, '');
    out.push({ field: head[1], name: head[2], type: head[3], size: data.length, bytes: Buffer.from(data, 'latin1').toString('base64') });
  }
  return out;
}

/** The file chooser a click opens: which input it is, and its accept and capture. */
async function choose(page, button, files) {
  const [chooser] = await Promise.all([page.waitForEvent('filechooser', { timeout: 10000 }), button.click()]);
  const input = await chooser.element().evaluate((i) => ({
    testid: i.getAttribute('data-testid'), accept: i.getAttribute('accept'), capture: i.getAttribute('capture'), multiple: i.multiple,
  }));
  await chooser.setFiles(files);
  return input;
}

await run(ID, async () => {
  const f = await createFirm('c37');
  const r = rand();
  const maggi = await createProduct(f.owner, `Maggi 70g ${r}`, 14, 50);
  const sharma = await createCustomer(f.owner, `Sharma Kirana ${r}`);
  await f.owner.post('/suppliers', { name: `Ramesh Traders ${r}` });
  const scan = [
    { parsedName: 'MAGGI 70G', quantity: 10, unitPrice: 12, sellingPrice: 14, productId: maggi.id, matchedName: maggi.name },
    { parsedName: 'SHAKTI ATTA 5KG', quantity: 2, unitPrice: 100, productId: null, matchedName: null },
  ];
  const duesLine = (n) => ({
    photo: 0, line: 1, name: `Sharma Kirana`, nameInEnglish: null, mobile: null, writtenRef: String(100 + n), date: null, dateText: null,
    amount: 1000 * n, readable: true, text: null, customerId: sharma.id, customerName: sharma.name, matchedBy: 'NAME',
    alreadyThere: false, alreadyAs: null, suggestions: [],
  });

  const browser = await launch();
  const details = {};
  const problems = [];
  const expect = (ok, what) => { if (!ok) problems.push(what); return ok; };
  try {
    // ── Phone (Pixel 7: touch, coarse pointer)
    const phone = await newContext(browser, { ...devices['Pixel 7'], timezoneId: 'Asia/Kolkata', locale: 'en-IN' });
    const page = await phone.newPage();
    const parses = [];
    const reads = [];
    await page.route('**/api/v1/bills/parse-image', (route) => {
      parses.push(filesOf(route.request()));
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(scan) });
    });
    await page.route('**/api/v1/customers/opening-dues/read', (route) => {
      const files = filesOf(route.request());
      reads.push(files);
      const n = reads.length;
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({
        photos: [{ index: 0, name: files[0]?.name ?? '', lines: 1, error: null }], lines: [duesLine(n)],
      }) });
    });
    await signIn(page, f.email, f.password);
    details.phoneSignals = await page.evaluate(() => ({ coarse: matchMedia('(pointer: coarse)').matches, touch: navigator.maxTouchPoints, width: innerWidth }));

    // a. Bills
    await page.goto(`${WEB}/bills`);
    const camBtn = page.getByTestId('bill-photo-camera');
    await camBtn.waitFor({ timeout: 20000 });
    const addBill = page.getByRole('button', { name: 'Add Bill' });
    const bills = { button: (await camBtn.innerText()).trim() };
    bills.nextToAddBill = await page.locator('.mobile-toolbar > button').evaluateAll((bs) => {
      const t = bs.map((b) => b.textContent.trim());
      return t.indexOf('Take photo') === t.indexOf('Add Bill') + 1;
    });
    bills.fits = await page.evaluate(() => {
      const bar = document.querySelector('.mobile-toolbar');
      return document.documentElement.scrollWidth <= innerWidth && [...bar.querySelectorAll('button')].every((b) => b.getBoundingClientRect().right <= innerWidth + 0.5);
    });
    await shot(page, 'c37-phone-bills-toolbar');
    const review = page.getByRole('dialog').filter({ hasText: 'Review extracted bill' });
    bills.cameraInput = await choose(page, camBtn, photo(`bill-${r}.png`));
    await review.waitFor({ timeout: 15000 });
    bills.cameraReview = await review.getByText(maggi.name).count() > 0 || (await review.innerText()).includes('MAGGI');
    await shot(page, 'c37-phone-bills-camera-review');
    await page.keyboard.press('Escape');
    await review.waitFor({ state: 'hidden', timeout: 5000 }).catch(async () => {
      await review.getByRole('button', { name: /Cancel|Close/ }).first().click();
      await review.waitFor({ state: 'hidden', timeout: 5000 });
    });
    bills.galleryInput = await choose(page, addBill, photo(`bill-${r}.png`));
    await review.waitFor({ timeout: 15000 });
    bills.galleryReview = (await review.innerText()).includes('MAGGI') || await review.getByText(maggi.name).count() > 0;
    await page.keyboard.press('Escape');
    await review.waitFor({ state: 'hidden', timeout: 5000 }).catch(async () => {
      await review.getByRole('button', { name: /Cancel|Close/ }).first().click();
    });
    bills.uploads = parses.slice(0, 2).map((p) => p.map(({ bytes, ...rest }) => rest));
    bills.sameUpload = parses.length === 2 && parses[0].length === 1 && parses[1].length === 1
      && parses[0][0].field === 'file' && parses[0][0].bytes === parses[1][0].bytes && parses[0][0].type === parses[1][0].type;
    details.bills = bills;
    expect(bills.button === 'Take photo' && bills.nextToAddBill, 'Bills: Take photo next to Add Bill');
    expect(bills.cameraInput.testid === 'bill-photo-camera-input' && bills.cameraInput.accept === 'image/*' && bills.cameraInput.capture === 'environment', 'Bills: the camera input');
    expect(bills.galleryInput.capture === null, 'Bills: Add Bill keeps the gallery input');
    expect(bills.cameraReview && bills.galleryReview && bills.sameUpload, 'Bills: the camera photo read as the gallery one');
    expect(bills.fits, 'Bills: the toolbar fits the phone');

    // b. Inventory → Update Inventory: since 8 Nov 2026 Bulk Import's sheet (a supplier's bill is read by
    //    POST /imports/read, then goes on to the "Update Inventory from Bill" review); since 11 Nov 2026 a
    //    file is taken only while the sheet is open, and photos are read together with Read.
    const imports = [];
    const invoice = {
      target: 'PURCHASE_LINES', suggestedTarget: 'PURCHASE_LINES', fileName: 'bill.png', format: 'IMAGE', kind: 'TEXT',
      docKind: 'INVOICE', pages: 1, pagesRead: 1, fields: [],
      mapping: { target: 'PURCHASE_LINES', table: 0, headerRow: 0, headerRows: 1, firstRow: 1, endRow: 2, columns: [],
        confidence: 0.9, level: 'OK', source: 'VISION', signature: null, titles: [], missing: [] },
      headingsSeen: [], titles: [], header: null,
      rows: scan.map((l, i) => ({ row: i, page: 0, status: 'OK', notes: [], raw: [l.parsedName, String(l.quantity), String(l.unitPrice)],
        values: { name: l.parsedName, qty: l.quantity, rate: l.unitPrice }, match: l.productId ? { id: l.productId, name: l.matchedName } : null })),
      counts: { rows: scan.length, ok: scan.length, check: 0, unread: 0, skippedTotal: 0, duplicate: 0, withBalance: 0 },
      canImport: true, notes: [],
    };
    await page.route('**/api/v1/imports/read**', (route) => {
      imports.push(filesOf(route.request()));
      return route.fulfill({ status: 200, contentType: 'application/json',
        body: JSON.stringify({ uploadId: '00000000-0000-4000-8000-000000000c37', preview: invoice }) });
    });
    await page.goto(`${WEB}/inventory`);
    const openUpdate = page.getByRole('button', { name: 'Update Inventory' });
    await openUpdate.waitFor({ timeout: 20000 });
    const inv = {};
    const sheet = page.getByTestId('bulk-import-sheet');
    const dialog = page.locator('[role="dialog"]', { hasText: 'Update Inventory from Bill' });
    for (const way of ['camera', 'gallery']) {
      await openUpdate.click();
      await sheet.waitFor();
      if (way === 'camera') {
        inv.buttons = await sheet.locator('button').evaluateAll((bs) => bs.map((b) => b.textContent.trim()).filter((t) => /photo|gallery|Choose/i.test(t)));
        await shot(page, 'c37-phone-inventory-upload');
      }
      const btn = sheet.getByTestId(way === 'camera' ? 'bulk-import-camera' : 'bulk-import-choose');
      inv[`${way}Input`] = await choose(page, btn, photo(`supplier-bill-${r}.png`));
      await sheet.getByTestId('bulk-import-read').click({ timeout: 10000 });
      inv[`${way}Review`] = await dialog.getByText(/Review 2 items/).first().waitFor({ timeout: 15000 }).then(() => true, () => false);
      if (way === 'camera') await shot(page, 'c37-phone-inventory-camera-review');
      await dialog.getByRole('button', { name: 'Cancel' }).click();
      await dialog.waitFor({ state: 'hidden', timeout: 5000 });
    }
    inv.uploads = imports.map((p) => p.map(({ bytes, ...rest }) => rest));
    inv.sameUpload = imports.length === 2 && imports[0].length === 1 && imports[1].length === 1 && imports[0][0].bytes === imports[1][0].bytes;
    details.inventory = inv;
    expect(inv.buttons?.includes('Take photo') && inv.buttons?.includes('Choose from gallery') && !inv.buttons?.includes('Choose Image'), 'Inventory: Take photo and Choose from gallery');
    expect(inv.cameraInput.testid === 'bulk-import-camera-input' && inv.cameraInput.accept === 'image/*' && inv.cameraInput.capture === 'environment', 'Inventory: the camera input');
    expect(inv.galleryInput.capture === null, 'Inventory: the gallery input has no capture');
    expect(inv.cameraReview && inv.galleryReview && inv.sameUpload, 'Inventory: the camera photo read as the gallery one');

    // c. Customers → Import Dues: two pages from the camera, one from the gallery
    await page.goto(`${WEB}/customers`);
    await page.getByRole('button', { name: 'Import Dues' }).click();
    const dues = page.getByRole('dialog', { name: 'Import Dues' });
    const takeBtn = dues.getByTestId('dues-camera');
    await takeBtn.waitFor({ timeout: 10000 });
    const d = {};
    d.buttons = await dues.locator('button').evaluateAll((bs) => bs.map((b) => b.textContent.trim()).filter((t) => /photo|gallery|Choose/i.test(t)));
    d.page1Input = await choose(page, takeBtn, photo(`khata-cam-1-${r}.png`));
    await dues.getByRole('button', { name: 'Read 1 photo' }).waitFor({ timeout: 10000 });
    d.page2Input = await choose(page, takeBtn, photo(`khata-cam-2-${r}.png`));
    await dues.getByRole('button', { name: 'Read 2 photos' }).waitFor({ timeout: 10000 });
    d.galleryInput = await choose(page, dues.getByRole('button', { name: 'Choose from gallery' }), photo(`khata-gallery-${r}.png`));
    await dues.getByRole('button', { name: 'Read 3 photos' }).waitFor({ timeout: 10000 });
    d.thumbnails = await dues.locator('img').evaluateAll((is) => is.map((i) => i.alt));
    await shot(page, 'c37-phone-dues-three-pages');
    await dues.getByRole('button', { name: 'Read 3 photos' }).click();
    await dues.getByText('Read and matched', { exact: true }).waitFor({ timeout: 20000 });
    await sleep(300);
    d.reads = reads.map((p) => p.map(({ bytes, ...rest }) => rest));
    const parts = reads.map((p) => p[0]);
    d.sameUpload = reads.length === 3 && reads.every((p) => p.length === 1 && p[0].field === 'photos')
      && parts.every((p) => p.bytes === parts[0].bytes && p.type === parts[0].type);
    d.names = parts.map((p) => p.name).sort();
    d.review = (await dues.innerText()).includes(sharma.name);
    await shot(page, 'c37-phone-dues-read');
    details.dues = d;
    expect(d.buttons.includes('Take photo') && d.buttons.includes('Choose from gallery') && !d.buttons.includes('Choose photos'), 'Import Dues: Take photo and Choose from gallery');
    expect([d.page1Input, d.page2Input].every((i) => i.testid === 'dues-camera-input' && i.accept === 'image/*' && i.capture === 'environment'), 'Import Dues: the camera input, twice');
    expect(d.galleryInput.capture === null && d.galleryInput.multiple, 'Import Dues: the gallery input');
    expect(d.thumbnails.length === 3, 'Import Dues: three pages listed');
    expect(d.sameUpload && d.names.length === 3 && d.review, 'Import Dues: the camera pages read as the gallery one');
    await phone.close();

    // ── e. Desktop: no Take photo anywhere
    const desk = await newContext(browser);
    const dp = await desk.newPage();
    await signIn(dp, f.email, f.password);
    // In the dialog when one is open (the Customers page has Bulk Import's own file input).
    // `whole`: count the page's file inputs, not only the open dialog's. Bulk Import's own picker sits
    // beside its sheet (BulkImportExportCSV), and since 13 Nov 2026 the sheet has no camera input on a
    // computer, so the dialog alone holds none.
    const none = async (whole = false) => dp.evaluate((all) => {
      const scope = (all ? null : document.querySelector('[role=dialog]')) ?? document;
      return {
        take: [...document.querySelectorAll('button')].filter((b) => /Take photo|Choose from gallery/.test(b.textContent)).length,
        capture: document.querySelectorAll('input[capture]').length,
        files: scope.querySelectorAll('input[type=file]').length,
      };
    }, whole);
    const dk = {};
    await dp.goto(`${WEB}/bills`);
    await dp.getByRole('button', { name: 'Add Bill' }).waitFor({ timeout: 20000 });
    dk.bills = await none();
    await dp.goto(`${WEB}/inventory`);
    // Update Inventory: Bulk Import's sheet (8 Nov 2026), "Choose photos or files" with no touch.
    await dp.getByRole('button', { name: 'Update Inventory' }).click({ timeout: 20000 });
    const dSheet = dp.getByTestId('bulk-import-sheet');
    await dSheet.getByRole('button', { name: 'Choose photos or files' }).waitFor({ timeout: 10000 });
    dk.inventory = await none(true);
    await dSheet.getByRole('button', { name: 'Close' }).click();
    await dp.goto(`${WEB}/customers`);
    await dp.getByRole('button', { name: 'Import Dues' }).click();
    const dDues = dp.getByRole('dialog', { name: 'Import Dues' });
    await dDues.getByRole('button', { name: 'Choose photos' }).waitFor({ timeout: 10000 });
    dk.dues = await none();
    await shot(dp, 'c37-desktop-dues');
    details.desktop = dk;
    expect(Object.values(dk).every((v) => v.take === 0), 'Desktop: no Take photo');
    // A computer has no camera input at all: Bulk Import's sheet renders it on phones only (owner, 12 Nov 2026).
    expect(Object.values(dk).every((v) => v.capture === 0), 'Desktop: no input with capture');
    expect(Object.values(dk).every((v) => v.files === 1), 'Desktop: one picker input');
    await desk.close();
  } finally {
    await browser.close();
  }

  verdict(ID, problems.length === 0,
    problems.length === 0
      ? 'On a Pixel 7 (touch) Bills shows Take photo next to Add Bill, Update Inventory and Import Dues show Take photo and Choose from gallery; each Take photo opens its own input (accept image/*, capture environment), and its photo was read exactly as the same photo from the gallery (same field, type and bytes to parse-image / opening-dues/read), reaching the review. Import Dues took two pages from the camera and one from the gallery, and read all three. The Bills toolbar fits the phone. At 1440 px with no touch there is no Take photo on any of the three, and no input with capture on any of them.'
      : `Wrong: ${problems.join('; ')}.`,
    details);
});
