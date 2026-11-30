// C7: Import Dues from photos, and the two ways to take a payment on the Customers page
// (27 Oct 2026).
//
// The photo reading is stubbed with page.route (Sarvam isn't available in checks): two photos
// come back with lines matched by mobile and by name, an undated one, a name that matches nobody
// ("Ramesh K."), a line that couldn't be read, a bill already saved before (caught by the server)
// and one flagged as already there. Correct behaviour asserted, as the owner:
// - Import Dues sits next to Bulk Import; the review shows "Read and matched" and "Couldn't read
//   or match"; an edited amount, a line entered by hand for the unreadable one, a skipped one and
//   a line added by hand all save as shown; the toast after saving (since 11 Nov 2026; the result box went) counts the bills saved, the customers, what
//   wasn't added and what was already there; the customers' dues go up by exactly that.
// - No bill number is typed anywhere (decided 28 Oct 2026): there's no "Bill no." field; a number
//   the photo shows is a note ("Written as 112"); Munim numbers each saved bill
//   OD-{its date, or today}-{counter}, checked through the API, shown in the payment dialog and Bill History.
// - Record Payment, Lump sum: it clears the oldest first (no date = oldest) and part-pays the next,
//   saved that way; since 2 Nov 2026 (owner) the dialog lists no bills for it. Bill by bill: a bare
//   Rs 5,000 marks the older of two Rs 5,000 bills in the list to pick from (no separate preview
//   since 2 Nov 2026) and clears it; an amount matching nothing can't be recorded; a picked opening
//   due is part-paid. Payment History shows each payment's mode and no opening dues; Bill History lists
//   the opening dues (since 25 Nov 2026, owner).
import fs from 'node:fs';
import path from 'node:path';
import {
  createCustomer, createFirm, createProduct, launch, newContext, shot, signIn, verdict, run, rand, sleep, WEB, RESULTS,
} from './lib.mjs';

const ID = 'C7';
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=', 'base64');

/** "2026-09-17", 1 → "OD-17-09-26-0001": an opening due's number (OpeningDueNumberGenerator). */
const od = (iso, n) => {
  const [y, m, d] = iso.split('-');
  return `OD-${d}-${m}-${y.slice(2)}-${String(n).padStart(4, '0')}`;
};

const daysAgo = (n) => {
  const d = new Date();
  d.setDate(d.getDate() - n);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
};

/** A line as the server's read endpoint returns it (DuesPhotoReadResponse.Line). */
const line = (n, fields) => ({
  photo: 0, line: n, name: null, nameInEnglish: null, mobile: null, writtenRef: null, date: null, dateText: null,
  amount: null, readable: true, text: null, customerId: null, customerName: null, matchedBy: null, alreadyThere: false,
  alreadyAs: null, suggestions: [], ...fields,
});

await run(ID, async () => {
  const f = await createFirm('c7');
  const r = rand();
  const sharma = await createCustomer(f.owner, `Sharma Kirana ${r}`);
  const gupta = await createCustomer(f.owner, `Gupta General ${r}`);
  const ramesh = await createCustomer(f.owner, `Ramesh Provision ${r}`);
  const d0 = daysAgo(50), d1 = daysAgo(30), d2 = daysAgo(20), d3 = daysAgo(10), today = daysAgo(0);
  // The firm's own Customers columns (owner, 22 Nov 2026): read from the photos, checked in the review, saved on the customer.
  const cols = await f.owner.put('/columns/customers', [
    { name: 'Route', kind: 'text' },
    { name: 'Grade', kind: 'choice', choices: ['A', 'B'] },
  ]);
  const colList = Array.isArray(cols) ? cols : cols?.columns ?? [];
  const route = colList.find((c) => c.name === 'Route')?.key;
  const grade = colList.find((c) => c.name === 'Grade')?.key;
  // Already in Munim from an earlier import: Sharma's bill 142, Gupta's bill 50 (numbers on the paper).
  await f.owner.post('/customers/opening-dues', { lines: [
    { customerId: sharma.id, writtenRef: '142', billDate: d0, amount: 5000, source: 'PHOTO' },
    { customerId: gupta.id, writtenRef: '50', billDate: null, amount: 1200, source: 'PHOTO' },
  ] });
  const od50 = (await f.owner.get(`/customers/${gupta.id}/opening-dues`)).find((d) => d.writtenRef === '50')?.reference;
  // Two Rs 5,000 bills on credit for Gupta, the first one older.
  const item = await createProduct(f.owner, `Ghee Tin ${r}`, 5000, 50);
  const bill1 = await f.owner.post('/bills', { customerId: gupta.id, items: [{ productId: item.id, quantity: 1 }], paidAmount: 0 });
  await sleep(1100);
  const bill2 = await f.owner.post('/bills', { customerId: gupta.id, items: [{ productId: item.id, quantity: 1 }], paidAmount: 0 });

  const photo1 = { photos: [{ index: 0, name: 'khata-page-1.jpg', lines: 5, error: null }], lines: [
    line(1, { name: 'Sharma Kirana', mobile: sharma.phone, writtenRef: '112', date: d1, amount: 6000, customerId: sharma.id, customerName: sharma.name, matchedBy: 'MOBILE', own: { [route]: 'North-2' } }),
    line(2, { name: 'Sharma Kirana', writtenRef: '140', amount: 7500, customerId: sharma.id, customerName: sharma.name, matchedBy: 'NAME', own: { [route]: 'North-3' } }),
    line(3, { name: `gupta general ${r}`, writtenRef: '77', date: d2, amount: 9800, customerId: gupta.id, customerName: gupta.name, matchedBy: 'NAME' }),
    line(4, { name: 'Ramesh K.', amount: 2300, suggestions: [{ id: ramesh.id, name: ramesh.name, phone: ramesh.phone, city: 'Indore' }] }),
    line(5, { readable: false, text: 'Gup.. ?? 4,5?0' }),
  ] };
  const photo2 = { photos: [{ index: 0, name: 'khata-page-2.jpg', lines: 2, error: null }], lines: [
    line(1, { name: 'Sharma Kirana', writtenRef: '142', date: d0, amount: 5000, customerId: sharma.id, customerName: sharma.name, matchedBy: 'NAME' }),
    line(2, { name: `Gupta General ${r}`, writtenRef: '50', amount: 1200, customerId: gupta.id, customerName: gupta.name, matchedBy: 'NAME', alreadyThere: true, alreadyAs: od50 }),
  ] };
  const files = [1, 2].map((n) => {
    const file = path.join(RESULTS, `khata-page-${n}-${r}.png`);
    fs.writeFileSync(file, PNG);
    return file;
  });

  const browser = await launch();
  try {
    const page = await (await newContext(browser)).newPage();
    let reads = 0;
    let multipart = true;
    await page.route('**/api/v1/customers/opening-dues/read', async (route) => {
      reads++;
      const req = route.request();
      const body = (req.postDataBuffer() ?? Buffer.alloc(0)).toString('latin1');
      multipart = multipart && req.method() === 'POST' && /multipart\/form-data/.test(req.headers()['content-type'] ?? '')
        && body.includes('name="photos"');
      // Answered by the photo sent, not by arrival: the dialog reads two photos at once, and either can arrive first.
      const second = body.includes(`filename="khata-page-2-${r}`);
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(second ? photo2 : photo1) });
    });
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/customers`);

    // ── Import Dues, next to Bulk Import
    const importBtn = page.getByRole('button', { name: 'Import Dues' });
    await importBtn.waitFor({ timeout: 20000 });
    const toolbar = await page.locator('button').evaluateAll((bs) => bs.map((b) => b.textContent.trim()));
    const nextToBulk = toolbar.indexOf('Import Dues') === toolbar.indexOf('Bulk Import') + 1;
    await importBtn.click();
    const dialog = page.getByRole('dialog', { name: 'Import Dues' });
    await dialog.locator('input[type="file"]').setInputFiles(files);
    await dialog.getByRole('button', { name: 'Read 2 photos' }).waitFor();
    await shot(page, 'c7-choose-photos');
    await dialog.getByRole('button', { name: 'Read 2 photos' }).click();
    await dialog.getByText('Read and matched', { exact: true }).waitFor({ timeout: 20000 });
    await sleep(300);
    const checkText = await dialog.innerText();
    const reviewOk = /Need you\s*2 lines/i.test(checkText) && checkText.includes('Already in Munim')
      && checkText.includes('"Ramesh K."') && checkText.includes('Gup.. ?? 4,5?0')
      && checkText.includes(`Did you mean ${ramesh.name}`) && checkText.includes('counts as the oldest due')
      && checkText.includes('Written as 112') && checkText.includes('Written as 140 · No date on the photo')
      && checkText.includes(`written as 50 · Rs 1,200 was imported before as ${od50}`)
      && checkText.includes('Munim numbers each bill when you save');
    // No bill number to type anywhere in the review.
    let billNoFields = await dialog.getByLabel('Bill no.').count() + (/Bill no\./i.test(checkText) ? 1 : 0);
    await shot(page, 'c7-check-what-we-read');

    // Edit an amount: Sharma's bill 140 is Rs 7,000, not 7,500.
    const sharmaGroup = dialog.getByTestId('dues-group').filter({ hasText: sharma.name });
    await sharmaGroup.getByLabel('Amount').nth(1).fill('7000');
    // The unreadable line: entered by hand for Gupta.
    const unreadable = dialog.getByTestId('dues-needs-you').filter({ hasText: "Couldn't read" });
    await unreadable.getByRole('button', { name: 'Pick a customer' }).click();
    const picker = page.getByRole('dialog', { name: 'Select customer' });
    await picker.getByPlaceholder(/Search by name/).fill(`Gupta General ${r}`);
    await picker.getByRole('button', { name: new RegExp(`Gupta General ${r}`) }).first().click();
    billNoFields += await unreadable.getByLabel('Bill no.').count();
    await unreadable.getByLabel('Date').fill(d3);
    await unreadable.getByLabel('Amount').fill('4570');
    await unreadable.getByRole('button', { name: 'Add', exact: true }).click();
    // "Ramesh K.": skipped.
    await dialog.getByTestId('dues-needs-you').filter({ hasText: 'Ramesh K.' }).getByRole('button', { name: 'Skip' }).click();
    // A bill the photos missed: added by hand.
    await dialog.getByRole('button', { name: '+ Add a line by hand' }).click();
    const typed = dialog.getByTestId('dues-needs-you').filter({ hasText: 'A line typed by hand' });
    await typed.getByRole('button', { name: 'Pick a customer' }).click();
    await picker.getByPlaceholder(/Search by name/).fill(`Ramesh Provision ${r}`);
    await picker.getByRole('button', { name: new RegExp(`Ramesh Provision ${r}`) }).first().click();
    billNoFields += await typed.getByLabel('Bill no.').count();
    await typed.getByLabel('Amount').fill('1500');
    await typed.getByRole('button', { name: 'Add', exact: true }).click();
    // The own columns, per customer: Sharma's Route as read (the later line's), Gupta's Grade picked here.
    const routeShown = await dialog.getByTestId(`dues-own-${route}-${sharma.id}`).inputValue();
    await dialog.getByTestId(`dues-own-${grade}-${gupta.id}`).selectOption('B');
    const summary = await dialog.getByTestId('dues-summary').innerText();
    await shot(page, 'c7-check-after-edits');

    await dialog.getByRole('button', { name: /^Save 6 bills/ }).click();
    // Since 11 Nov 2026 the dialog closes on saving and a toast sums it up (the result box went); the
    // numbers Munim gave each bill (OD-…) are checked through the API below (savedOk).
    const toast = page.getByText(/^Saved \d+ bills? \(Rs\. [\d,]+\.\d\d\)/).first();
    await toast.waitFor({ timeout: 20000 });
    const result = (await toast.innerText()).trim();
    const resultOk = /^Saved 5 bills \(Rs\. 28,870\.00\) · 2 already in Munim · 1 not added$/.test(result);
    await shot(page, 'c7-saved-result');
    await dialog.waitFor({ state: 'hidden', timeout: 10000 });

    const byId = async () => Object.fromEntries((await f.owner.get('/customers?size=100')).content.map((c) => [c.id, Number(c.totalDue)]));
    const dues = await byId();
    const guptaDues = await f.owner.get(`/customers/${gupta.id}/opening-dues`);
    const rameshDues = await f.owner.get(`/customers/${ramesh.id}/opening-dues`);
    const sharmaDues = await f.owner.get(`/customers/${sharma.id}/opening-dues`);
    // Each one's number, by the number written on the paper.
    const num = Object.fromEntries([...sharmaDues, ...guptaDues].filter((d) => d.writtenRef).map((d) => [d.writtenRef, d.reference]));
    const savedOk = dues[sharma.id] === 18000 && dues[gupta.id] === 25570 && dues[ramesh.id] === 1500
      && num['142'] === od(d0, 1) && num['112'] === od(d1, 1) && num['140'] === od(today, 2)
      && num['50'] === od(today, 1) && num['77'] === od(d2, 1)
      && guptaDues.some((d) => d.reference === od(d3, 1) && d.writtenRef === null && d.source === 'TYPED'
        && d.billDate === d3 && Number(d.amount) === 4570)
      && rameshDues.length === 1 && rameshDues[0].reference === od(today, 3) && rameshDues[0].writtenRef === null
      && rameshDues[0].source === 'TYPED';
    // The own columns saved on the customers; Ramesh, with none, has none.
    const extraOf = async (c) => (await f.owner.get(`/customers/${c.id}`)).extra ?? {};
    const ownSaved = { sharma: await extraOf(sharma), gupta: await extraOf(gupta), ramesh: await extraOf(ramesh) };
    const ownOk = routeShown === 'North-3' && ownSaved.sharma[route] === 'North-3' && ownSaved.sharma[grade] === undefined
      && ownSaved.gupta[grade] === 'B' && ownSaved.gupta[route] === undefined && Object.keys(ownSaved.ramesh).length === 0;

    // ── Lump sum on Sharma: 140 (no date) cleared, 142 part-paid, 112 untouched
    const rowOf = (name) => page.getByText(name, { exact: true }).locator('xpath=..');
    await rowOf(sharma.name).getByRole('button', { name: 'Record Payment' }).click();
    let pay = page.getByRole('dialog');
    await pay.getByPlaceholder('Enter amount').fill('10000');
    // Lump sum lists no bills (owner, 2 Nov 2026): nothing names the dues it will clear, and no problem.
    await sleep(300);
    const lumpPreview = await pay.innerText();
    const lumpPreviewOk = ![num['140'], num['142'], num['112']].some((n) => lumpPreview.includes(n))
      && await pay.getByRole('radiogroup').count() === 0 && await pay.getByRole('alert').count() === 0;
    await sleep(300); // let the cards' colour transition finish
    await shot(page, 'c7-payment-lump-sum');
    await pay.getByRole('button', { name: 'Record Payment' }).click();
    const lumpToast = await page.getByText(/^Rs\. 10,000\.00 recorded/).first().innerText({ timeout: 15000 });
    const sharmaOpen = await f.owner.get(`/customers/${sharma.id}/open-dues`);
    const lumpOk = (await byId())[sharma.id] === 8000
      && sharmaOpen.map((o) => `${o.reference}:${Number(o.due)}`).join(',') === `${num['142']}:2000,${num['112']}:6000`;

    // ── Bill by bill on Gupta: a bare Rs 5,000 clears the older bill
    await rowOf(gupta.name).getByRole('button', { name: 'Record Payment' }).click();
    pay = page.getByRole('dialog');
    await pay.getByRole('button', { name: /Bill by bill/ }).click();
    await pay.getByPlaceholder('Enter amount').fill('5000');
    // The list to pick from marks the bill the amount matches: the older of the two (2 Nov 2026: no
    // separate preview line).
    const radioOf = (ref) => pay.getByRole('radio', { name: new RegExp(`^Bill ${ref.replace(/[-]/g, '\\-')}\\b`) });
    await radioOf(bill1.billNumber).and(pay.locator('[aria-checked="true"]')).waitFor({ timeout: 15000 });
    const matchPreview = await pay.getByRole('radiogroup').innerText();
    const matchOk = await radioOf(bill1.billNumber).getAttribute('aria-checked') === 'true'
      && await radioOf(bill2.billNumber).getAttribute('aria-checked') === 'false'
      && await pay.locator('[role="radio"][aria-checked="true"]').count() === 1;
    await sleep(300); // let the cards' colour transition finish
    await shot(page, 'c7-payment-bill-by-bill');
    await pay.getByRole('button', { name: 'Record Payment' }).click();
    const billToast = await page.getByText(/^Rs\. 5,000\.00 recorded against 1 bill/).first().innerText({ timeout: 15000 });
    await sleep(500);

    // An amount no bill has can't be recorded; a picked opening due is part-paid.
    await rowOf(gupta.name).getByRole('button', { name: 'Record Payment' }).click();
    pay = page.getByRole('dialog');
    await pay.getByRole('button', { name: /Bill by bill/ }).click();
    await pay.getByPlaceholder('Enter amount').fill('1234');
    await pay.getByRole('alert').filter({ hasText: 'No bill or opening due has exactly Rs 1,234 due' }).waitFor();
    const noMatchBlocked = await pay.getByRole('button', { name: 'Record Payment' }).isDisabled();
    await pay.getByRole('radio', { name: new RegExp(`Opening due\\s*${num['77']}`) }).click();
    await pay.getByPlaceholder('Enter amount').fill('2000');
    // The picked one stays marked with the amount changed; no problem shown.
    const pickPreview = await pay.getByRole('radiogroup').innerText();
    const pickMarked = await pay.getByRole('radio', { name: new RegExp(`Opening due\\s*${num['77']}`) }).getAttribute('aria-checked') === 'true'
      && await pay.getByRole('alert').count() === 0;
    await pay.getByRole('button', { name: 'Record Payment' }).click();
    await page.getByText(/^Rs\. 2,000\.00 recorded against 1 opening due/).first().waitFor({ timeout: 15000 });
    const bills = Object.fromEntries(await Promise.all([bill1, bill2]
      .map(async (b) => [b.id, Number((await f.owner.get(`/bills/${b.id}`)).dueAmount)])));
    const guptaOpen = await f.owner.get(`/customers/${gupta.id}/open-dues`);
    const billByBillOk = matchOk && noMatchBlocked && pickMarked
      && bills[bill1.id] === 0 && bills[bill2.id] === 5000
      && guptaOpen.some((o) => o.reference === num['77'] && Number(o.due) === 7800)
      && (await byId())[gupta.id] === 25570 - 5000 - 2000;

    // ── Payment History: each payment's mode, and no opening dues (they're in Bill History)
    await rowOf(gupta.name).getByRole('button', { name: 'Payment History' }).click();
    const panel = page.locator('.fixed.inset-0').filter({ hasText: 'Payment History' }).last();
    await panel.getByRole('button', { name: /\d+ payments?\b/ }).first().click({ timeout: 15000 });
    await sleep(300);
    const historyText = await panel.innerText();
    const noDuesInPayments = (await panel.getByTestId('opening-dues').count()) === 0;
    await shot(page, 'c7-payment-history');
    // ── Bill History: the opening dues, with what's left on each
    await page.goto(`${WEB}/customers`);
    await rowOf(gupta.name).getByRole('button', { name: 'Bill History' }).click({ timeout: 20000 });
    const billPanel = page.locator('.fixed.inset-0').filter({ hasText: 'Bill History' }).last();
    const duesCard = billPanel.getByTestId('opening-dues');
    await duesCard.waitFor({ timeout: 15000 });
    const duesText = await duesCard.innerText();
    // Badges and headings are shown in capitals (CSS), which innerText keeps.
    const historyOk = (historyText.match(/Bill by bill/gi) ?? []).length >= 2 && !/Lump sum/i.test(historyText)
      && historyText.includes(`Cleared bill ${bill1.billNumber}`) && historyText.includes(`Rs 2,000 on opening due ${num['77']}`)
      && noDuesInPayments
      && /Opening dues[\s\S]*Rs 7,800 left/i.test(duesText)
      && duesText.includes(`Opening due ${num['77']}`) && duesText.includes('Written as 77')
      && duesText.includes(`Opening due ${od(d3, 1)}`);
    await shot(page, 'c7-bill-history-dues');
    const sharmaPayments = await f.owner.get(`/customers/${sharma.id}/payments`);
    const modesStored = sharmaPayments.length === 1 && sharmaPayments[0].allocation === 'LUMP_SUM';

    const details = { nextToBulk, reads, multipart, reviewOk, billNoFields, summary, result, resultOk, dues, num, savedOk,
      lumpPreview, lumpPreviewOk, lumpToast, lumpOk, matchPreview, matchOk, billToast, noMatchBlocked, pickPreview, pickMarked, billByBillOk, historyOk,
      modesStored, routeShown, ownSaved, ownOk };
    const correct = nextToBulk && reads === 2 && multipart && reviewOk && billNoFields === 0 && resultOk && savedOk && lumpPreviewOk
      && lumpOk && billByBillOk && historyOk && modesStored && ownOk;
    verdict(ID, correct,
      correct
        ? 'Import Dues (next to Bulk Import) read two stubbed photos with no Bill no. field anywhere (written numbers shown as notes); the review took an edit, a hand-entered line, a skip and a line added by hand; the result named 3 customers updated (5 bills, Rs 28,870) with the numbers Munim gave them (OD-…), 1 not added and 2 already there, and the dues rose by exactly that; the firm’s own Customers columns read from the photos showed per customer (Sharma’s Route the later line’s North-3), a Grade picked in the review, and both were saved on the customers. Lump sum (no bills listed) cleared the undated opening due and part-paid the next; bill by bill marked and cleared the older of two Rs 5,000 bills, refused an amount matching nothing and part-paid a picked opening due; Payment History shows each mode.'
        : 'Import Dues or the payment modes did not behave as expected.',
      details);
  } finally {
    await browser.close();
    for (const file of files) fs.rmSync(file, { force: true });
  }
});
