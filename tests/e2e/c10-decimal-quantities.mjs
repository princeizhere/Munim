// C10: decimal quantities everywhere (27 Oct 2026).
//
// "We can give partial products as well to the customers": a trader sells 2.5 kg haldi.
// Correct behaviour asserted:
// - (a) on the Billing screen, 2.5 typed into a line's quantity stays 2.5, the line shows
//   Rs. 100.00 (2.5 × Rs 40), and the saved bill has quantity 2.5 and a total of Rs 100;
// - (b) stock goes from 10 to 7.5, on the product and in the database;
// - (c) the bill (its panel on the Bills page) shows 2.5, its share text says "× 2.5 kg @", and its
//   PDF downloads (the PDF's text is checked by the server test DecimalQuantityTest);
// - (d) Quick Adjust takes 0.5: it opens on 7.5, counting 8 saves a change of +0.5, and the
//   stock is 8.
import { API, WEB, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, sql, verdict, openPayment } from './lib.mjs';

const ID = 'C10';

await run(ID, async () => {
  const f = await createFirm('c10');
  const name = `Haldi ${rand()}`;
  const haldi = await createProduct(f.owner, name, 40, 10, { unit: 'kg' });

  const browser = await launch();
  try {
    const page = await (await newContext(browser)).newPage();
    await signIn(page, f.email, f.password);

    // (a) Bill 2.5 kg on the Billing screen.
    await page.goto(`${WEB}/billing`);
    await page.getByText(name).first().click();
    const qty = page.getByLabel(`Quantity for ${name}`);
    await qty.waitFor({ timeout: 15000 });
    await qty.fill('2.5');
    await sleep(300);
    const typed = await qty.inputValue();
    const lineShown = (await page.locator('body').innerText()).includes('Rs. 100.00');
    await shot(page, 'c10-billing-2.5');
    let posted = null;
    page.on('request', (r) => {
      if (r.method() === 'POST' && new URL(r.url()).pathname === '/api/v1/bills') posted = r.postDataJSON();
    });
    await openPayment(page);
    const [resp] = await Promise.all([
      page.waitForResponse((res) => new URL(res.url()).pathname === '/api/v1/bills' && res.request().method() === 'POST',
        { timeout: 15000 }),
      page.getByRole('button', { name: 'Save Bill' }).click(),
    ]);
    const saved = await resp.json();
    const bill = await f.owner.get(`/bills/${saved.id}`);
    const line = bill.items.find((i) => i.productId === haldi.id);
    const billOk = resp.status() === 201 && typed === '2.5' && lineShown && posted?.items?.[0]?.quantity === 2.5
      && Number(line?.quantity) === 2.5 && Number(line?.totalPrice) === 100 && Number(bill.totalAmount) === 100;

    // (b) Stock 10 -> 7.5.
    const stockAfterBill = (await f.owner.get(`/products/${haldi.id}`)).stockQuantity;
    const dbLine = sql(`select quantity from bill_items where bill_id=${saved.id}`);
    const dbStock = sql(`select stock_quantity from products where id=${haldi.id}`);
    const stockOk = stockAfterBill === 7.5 && Number(dbLine) === 2.5 && Number(dbStock) === 7.5;

    // (c) The bill (its panel on the Bills page), its share text and its PDF.
    await page.goto(`${WEB}/bills?bill=${saved.id}`);
    const billPanel = page.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
    await billPanel.getByText(name).first().waitFor({ timeout: 15000 });
    await sleep(500);
    const panelText = await billPanel.innerText();
    const pageShows = /\b2\.5\b/.test(panelText) && !panelText.includes('2.500');
    await shot(page, 'c10-bill-panel');
    const share = (await f.owner.get(`/bills/${saved.id}/share-text`)).text;
    const shareOk = share.includes(`${name} × 2.5 kg @`);
    const pdf = await fetch(`${API}/api/v1/bills/${saved.id}/pdf`, { headers: { Cookie: f.owner.cookie, 'X-Shop-Id': String(f.shopId) } });
    const pdfHead = Buffer.from(await pdf.arrayBuffer()).subarray(0, 5).toString();
    const pdfOk = pdf.status === 200 && pdfHead === '%PDF-';

    // (d) Quick Adjust: counted 8 on 7.5 is +0.5.
    await page.goto(`${WEB}/inventory`);
    const adjust = page.getByRole('button', { name: `Quick adjust ${name}` });
    await adjust.waitFor({ timeout: 20000 });
    await adjust.click();
    const dialog = page.getByRole('dialog');
    await dialog.getByRole('heading', { name: 'Quick Adjust' }).waitFor();
    const counted = dialog.getByLabel('Counted stock');
    const prefilled = await counted.inputValue();
    await counted.fill('8');
    let adjustBody = null;
    page.on('request', (r) => {
      if (r.method() === 'POST' && new URL(r.url()).pathname === '/api/v1/inventory/adjust') adjustBody = r.postDataJSON();
    });
    const [adjustResp] = await Promise.all([
      page.waitForResponse((res) => new URL(res.url()).pathname === '/api/v1/inventory/adjust' && res.request().method() === 'POST',
        { timeout: 15000 }),
      dialog.getByRole('button', { name: 'Save', exact: true }).click(),
    ]);
    await sleep(800);
    await shot(page, 'c10-quick-adjust');
    const stockAfterAdjust = (await f.owner.get(`/products/${haldi.id}`)).stockQuantity;
    const history = await f.owner.get(`/inventory/history/${haldi.id}`);
    const adjustRow = history.find((h) => h.changeType === 'ADJUSTMENT');
    const adjustOk = adjustResp.status() < 300 && prefilled === '7.5' && adjustBody?.quantityChange === 0.5
      && stockAfterAdjust === 8 && Number(adjustRow?.quantityChange) === 0.5;

    const details = {
      typed, lineShown, posted: posted?.items, status: resp.status(), line: line && { quantity: line.quantity, totalPrice: line.totalPrice },
      total: bill.totalAmount, billOk, stockAfterBill, dbLine, dbStock, stockOk, pageShows, share, shareOk,
      pdf: { status: pdf.status, head: pdfHead }, pdfOk, prefilled, adjustBody, adjustStatus: adjustResp.status(),
      stockAfterAdjust, adjustRow: adjustRow && { quantityChange: adjustRow.quantityChange, before: adjustRow.stockBefore, after: adjustRow.stockAfter },
      adjustOk,
    };
    const correct = billOk && stockOk && pageShows && shareOk && pdfOk && adjustOk;
    verdict(ID, correct,
      correct
        ? `Billed 2.5 kg of ${name} at Rs 40 (Rs 100) from the Billing screen; stock went 10 -> 7.5; the bill page and share text show 2.5 and the PDF downloads; Quick Adjust opened on 7.5 and counting 8 saved +0.5.`
        : 'Decimal quantities did not behave as expected (see details).',
      details);
  } finally {
    await browser.close();
  }
});
