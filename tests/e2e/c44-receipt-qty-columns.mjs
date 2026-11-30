// C44 (22 Nov 2026): the 80 mm receipt's quantity reads as two columns (owner: "the number should be one
// below each other and unit start from same level"). Correct behaviour asserted, on a printed receipt with
// lines of 1 PKT, 12 PC, 2.5 KG and 100 CART:
//   1. Every line shows its number and its unit ("1 PKT", "12 PC"), PC too.
//   2. The numbers are right-aligned to one edge, one under the other.
//   3. Every unit starts at one place.
//   4. Every rate starts at one place too (its end goes where its digits run to), and nothing runs past the paper.
import { createCustomer, createFirm, createProduct, launch, newContext, run, shot, signIn, sleep, until, verdict, WEB } from './lib.mjs';

const ID = 'C44';

/** printBill writes the receipt into a hidden frame and calls its print(): kept here, measured, no dialog. */
const catchPrints = (page) => page.evaluate(() => {
  window.__printed = [];
  new MutationObserver((records) => {
    for (const node of records.flatMap((r) => [...r.addedNodes])) {
      if (node.tagName !== 'IFRAME' || !node.contentWindow || node.getAttribute('src')) continue;
      const win = node.contentWindow;
      win.print = () => {
        const d = win.document;
        const paper = d.querySelector('.rcpt-paper')?.getBoundingClientRect();
        const box = (el) => { const r = el.getBoundingClientRect(); return { left: r.left, right: r.right }; };
        window.__printed.push({
          paper: paper ? { left: paper.left, right: paper.right } : null,
          lines: [...d.querySelectorAll('.rcpt-item .rcpt-line')].map((l) => {
            const [name, qty, unit, rate] = [...l.children];
            return { name: name.innerText, qty: qty.innerText, unit: unit.innerText, rate: rate.innerText,
              qtyBox: box(qty), unitBox: box(unit), rateBox: box(rate), qtyText: textRight(qty), unitText: textLeft(unit),
              rateText: textLeft(rate), rateEnd: textRight(rate) };
          }),
          html: d.documentElement.outerHTML,
        });
        // Where the text itself sits, not its cell: a Range around the cell's text.
        function textRange(el) { const r = d.createRange(); r.selectNodeContents(el); return r.getBoundingClientRect(); }
        function textRight(el) { return textRange(el).right; }
        function textLeft(el) { return textRange(el).left; }
      };
    }
  }).observe(document.body, { childList: true });
});

await run(ID, async () => {
  const f = await createFirm('c44');
  const atta = await createProduct(f.owner, 'Ashirwad Atta', 149.2, 50, { unit: 'PKT', mrp: 175 });
  const maggi = await createProduct(f.owner, 'Maggi Noodles', 36.86, 500, { unit: 'PC', mrp: 45 });
  const sugar = await createProduct(f.owner, 'Sugar', 42, 200, { unit: 'KG', mrp: 48 });
  const bar = await createProduct(f.owner, 'Xpert Bar', 1700, 500, { unit: 'CART', mrp: 10 });
  const shop = await createCustomer(f.owner, 'Sharma Kirana', '98765' + String(Date.now()).slice(-5));
  const want = [['1', 'PKT'], ['12', 'PC'], ['2.5', 'KG'], ['100', 'CART']];
  const bill = await f.owner.post('/bills', {
    customerId: shop.id,
    items: [
      { productId: atta.id, quantity: 1, price: 149.2 },
      { productId: maggi.id, quantity: 12, price: 36.86 },
      { productId: sugar.id, quantity: 2.5, price: 42 },
      { productId: bar.id, quantity: 100, price: 1700 },
    ],
    paymentMode: 'CASH', paidAmount: 0,
  });

  const browser = await launch();
  const problems = [];
  let printed;
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/bills?bill=${bill.id}`);
    const panel = page.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
    await panel.getByRole('heading', { name: bill.billNumber }).waitFor({ timeout: 20000 });
    await sleep(400); // it slides in
    await catchPrints(page);
    await panel.getByRole('button', { name: 'Print', exact: true }).click();
    const dialog = page.getByRole('dialog', { name: 'Print bill' });
    await dialog.getByRole('radio', { name: '80 mm' }).click();
    await dialog.getByRole('button', { name: 'Print', exact: true }).click();
    await until(async () => (await page.evaluate(() => window.__printed.length)) > 0, 10000, 'the 80 mm print');
    printed = await page.evaluate(() => window.__printed[0]);

    // The receipt as printed, for the eye.
    const paperPage = await ctx.newPage();
    await paperPage.setViewportSize({ width: 340, height: 700 });
    await paperPage.setContent(printed.html);
    await shot(paperPage, 'c44-receipt-80mm');
  } finally {
    await browser.close();
  }

  const lines = printed.lines;
  const near = (xs) => Math.max(...xs) - Math.min(...xs) <= 0.5;
  if (lines.length !== 4) problems.push(`the receipt has ${lines.length} item lines, not 4`);
  lines.forEach((l, i) => {
    const [n, u] = want[i] ?? [];
    if (l.qty !== n || l.unit !== u) problems.push(`line ${i + 1} reads "${l.qty} ${l.unit}", not "${n} ${u}"`);
  });
  if (!near(lines.map((l) => l.qtyText))) problems.push('the numbers are not right-aligned to one edge');
  if (!near(lines.map((l) => l.unitText))) problems.push('the units do not start at one place');
  if (!lines.every((l) => l.unitText > l.qtyText)) problems.push('a unit is not after its number');
  if (!lines.every((l) => l.rateBox.left >= l.unitBox.right)) problems.push('a unit runs into the rate');
  if (!near(lines.map((l) => l.rateText))) problems.push('the rates do not start at one place');
  if (near(lines.map((l) => l.rateEnd))) problems.push('the rates end at one edge, so they are still right-aligned');
  if (printed.paper && !lines.every((l) => l.rateEnd <= printed.paper.right)) problems.push('a rate runs past the paper');

  const evidence = {
    lines: lines.map((l) => ({ name: l.name, qty: l.qty, unit: l.unit, rate: l.rate,
      numberRight: Math.round(l.qtyText * 10) / 10, unitLeft: Math.round(l.unitText * 10) / 10, rateLeft: Math.round(l.rateText * 10) / 10, rateEnd: Math.round(l.rateEnd * 10) / 10 })),
  };
  return verdict(ID, problems.length === 0, problems.length
    ? `The receipt's quantity is wrong: ${problems.join('; ')}.`
    : `Bill ${bill.billNumber}'s 80 mm receipt reads 1 PKT, 12 PC, 2.5 KG and 100 CART: the numbers right-aligned one under the other, every unit starting at one place, and every rate starting at one place within the paper.`,
  evidence);
});
