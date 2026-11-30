// C42 (22 Nov 2026): tapping a bill's row on the Bills page opens the bill (owner: on a phone the eye
// icon is off to the side, past a sideways scroll). Correct behaviour asserted:
//   1. 390 px phone (touch): a tap on the row's customer name opens the bill's panel ("Bill details",
//      ?bill=<id>); closing it leaves the list.
//   2. The row's own icons still do their own thing: History opens the history panel, not the bill.
//   3. A computer: a click on the row opens the bill too, and the eye icon still does.
import { createFirm, createProduct, launch, newContext, run, shot, signIn, sleep, verdict, WEB } from './lib.mjs';

const ID = 'C42';

await run(ID, async () => {
  const f = await createFirm('c42');
  const p = await createProduct(f.owner, 'Dairy Milk', 10, 50, { mrp: 10 });
  const bill = await f.owner.post('/bills', { items: [{ productId: p.id, quantity: 2, price: 10 }], paymentMode: 'CASH', paidAmount: 20 });
  const browser = await launch();
  const problems = [];
  try {
    // 1 and 2: a phone.
    const phone = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const page = await phone.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/bills`);
    const row = page.getByTestId(`bill-row-${bill.billNumber}`);
    await row.waitFor({ timeout: 20000 });
    await row.getByText('Walk-in Customer').tap();
    const panel = page.getByRole('heading', { name: 'Bill details' });
    const opened = await panel.waitFor({ timeout: 10000 }).then(() => true, () => false);
    if (!opened) problems.push('phone: tapping the row did not open the bill');
    else if (!new URL(page.url()).searchParams.get('bill')) problems.push('phone: the bill opened without ?bill= in the address');
    await shot(page, 'c42-phone-opened');
    if (opened) {
      await page.getByRole('button', { name: 'Close' }).first().tap();
      await sleep(600);
    }
    // History is an icon on the row: it opens the history panel, not the bill.
    await row.getByRole('button', { name: `History of ${bill.billNumber}` }).tap();
    await sleep(1200);
    const url = new URL(page.url());
    if (!url.searchParams.get('history')) problems.push('phone: History on the row did not open the history');
    if (url.searchParams.get('bill')) problems.push('phone: History on the row opened the bill as well');
    await phone.close();

    // 3: a computer.
    const desk = await newContext(browser);
    const dp = await desk.newPage();
    await signIn(dp, f.email, f.password);
    await dp.goto(`${WEB}/bills`);
    const drow = dp.getByTestId(`bill-row-${bill.billNumber}`);
    await drow.waitFor({ timeout: 20000 });
    await drow.getByText('Walk-in Customer').click();
    if (!(await dp.getByRole('heading', { name: 'Bill details' }).waitFor({ timeout: 10000 }).then(() => true, () => false))) {
      problems.push('computer: clicking the row did not open the bill');
    }
    await dp.goto(`${WEB}/bills`);
    await drow.getByRole('button', { name: 'View Bill' }).click();
    if (!(await dp.getByRole('heading', { name: 'Bill details' }).waitFor({ timeout: 10000 }).then(() => true, () => false))) {
      problems.push('computer: the eye icon no longer opens the bill');
    }
    await desk.close();
  } finally {
    await browser.close();
  }
  verdict(ID, problems.length === 0,
    problems.length === 0
      ? 'A tap on a bill row opens its panel on a 390 px phone and a click does on a computer; the row\'s History icon still opens the history only, and the eye icon still opens the bill.'
      : problems.join('; '));
});
