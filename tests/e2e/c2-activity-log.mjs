// C2: who did what on a bill (activity log, 25–26 Oct 2026).
//
// There's no Activity page: a bill shows who did each thing to it, the way an order card says
// who took it. A cashier makes a bill; the owner takes a payment, edits it and cancels it. A bill
// opens in the Bills page's panel (the bill page was removed on 29 Oct 2026); since 30 Oct 2026
// that panel shows the bill and its items only, and its Payment History and History (the
// timeline) are in the bill's history panel (/bills?history=<id>, the History icon on its row).
// Correct behaviour asserted, as the cashier:
// - the bill opened by its address (/bills?bill=<id>) says "Billed by <cashier>" and is marked
//   Cancelled (since 1 Nov 2026 the panel is the bill as its customer reads it, with no status card:
//   who edited and cancelled it is in its History);
// - its history panel, opened by its address, lists the four steps in order in its History, each with
//   who did it, and what the edit changed. Since 1 Nov 2026 a cancel moves what the customer paid on
//   the bill to their lump sum (as a delete does): the panel's Payment History is empty, the cancel
//   step says "Payment moved: Rs 20 to <customer>'s lump sum", and that lump sum is still "Received
//   by <owner>" (read through the API);
// - from its row in the Bills list, View Bill opens the same panel, and the History icon the same
//   history;
// - there's no Activity link, and /activity leads nowhere.
import crypto from 'node:crypto';
import {
  Api, createCustomer, createFirm, createProduct, launch, newContext, shot, signIn, verdict, run, rand, sleep, WEB,
} from './lib.mjs';

const ID = 'C2';

await run(ID, async () => {
  const f = await createFirm('c2');
  const r = rand();
  const cashierEmail = `cashier-c2-${r}@verify.test`;
  const cashierPassword = 'Cash-' + crypto.randomBytes(5).toString('hex');
  const cashierName = `Imran ${r}`;
  const ownerName = 'Owner c2';
  await f.owner.post('/people', {
    name: cashierName, email: cashierEmail, password: cashierPassword, firms: [{ shopId: f.shopId, role: 'CASHIER' }],
  });
  const cashier = new Api(f.shopId);
  await cashier.login(cashierEmail, cashierPassword);

  const product = await createProduct(f.owner, `Maggi ${r}`, 55, 50);
  const customer = await createCustomer(f.owner, `Ram Traders ${r}`);
  const bill = await cashier.post('/bills', { customerId: customer.id, items: [{ productId: product.id, quantity: 2 }], paidAmount: 0 });
  await f.owner.post(`/bills/${bill.id}/payments`, { amount: 20, paymentMode: 'UPI' });
  await f.owner.put(`/bills/${bill.id}`, { customerId: customer.id, items: [{ productId: product.id, quantity: 3 }] });
  await f.owner.patch(`/bills/${bill.id}/cancel`);

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, cashierEmail, cashierPassword);
    await page.locator('nav a').first().waitFor({ timeout: 15000 });
    const hasActivityLink = await page.locator('nav a', { hasText: 'Activity' }).count() > 0;

    // The bill, opened by its address: who made it, and that it's cancelled, on the bill itself.
    await page.goto(`${WEB}/bills?bill=${bill.id}`);
    const billPanel = page.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
    const cancelledOnCard = async () => /\bCANCELLED\b/.test(await billPanel.getByTestId('bill-due').innerText());
    await billPanel.getByText('Nothing is due on a cancelled bill.').waitFor({ timeout: 15000 });
    const text = await billPanel.innerText();
    const header = text.includes(`Billed by ${cashierName}`) && await cancelledOnCard();
    await shot(page, 'c2-bill-who-did-what');

    // Its history panel, opened by its address: the payment and the timeline.
    await page.goto(`${WEB}/bills?history=${bill.id}`);
    const historyPanel = page.getByRole('dialog', { name: `History of bill ${bill.billNumber}` });
    await historyPanel.getByTestId('bill-history').waitFor({ timeout: 15000 });
    // The payment came off the bill when it was cancelled (1 Nov 2026): none left on it, the cancel
    // says where it went, and the customer's lump sum still says who took it.
    const paymentsCard = await historyPanel.getByTestId('bill-payments').innerText();
    const history = await historyPanel.getByTestId('bill-history').innerText();
    const noPaymentLeft = paymentsCard.includes('No payments recorded') && !paymentsCard.includes('Received by');
    const movedShown = history.includes(`Payment moved: Rs 20 to ${customer.name}'s lump sum`);
    const lumpSum = (await f.owner.get(`/customers/${customer.id}/payments`))[0] ?? {};
    const keptWho = Number(lumpSum.amount) === 20 && lumpSum.receivedByName === ownerName;
    const payment = noPaymentLeft && movedShown && keptWho;
    const order = [`${cashierName}`, 'made the bill', 'took a payment', 'edited the bill', 'cancelled the bill']
      .map((s) => history.indexOf(s));
    // Each step under its doer's name (the role between: "Owner c2 / Owner edited the bill").
    const by = (name, step) => new RegExp(`${name}\\s+(?:\\w+\\s+)?${step}`).test(history);
    const whoDid = by(cashierName, 'made the bill') && by(ownerName, 'took a payment') && by(ownerName, 'edited the bill')
      && by(ownerName, 'cancelled the bill');
    const historyInOrder = order.every((i) => i >= 0) && order.slice(1).every((i, k) => i > order[k]) && whoDid;
    const editShown = /Total:\s*Rs 110\s*→\s*Rs 165/.test(history);
    await shot(page, 'c2-bill-history');

    // The same, opened from the bill's row in the Bills list: View Bill, then the History icon.
    await historyPanel.getByRole('button', { name: 'Close' }).click();
    await page.waitForURL((u) => u.pathname === '/bills' && !u.searchParams.has('history'), { timeout: 15000 });
    const row = page.locator('div', { hasText: `#${bill.billNumber}` }).filter({ has: page.getByRole('button', { name: 'View Bill' }) }).last();
    await row.getByRole('button', { name: 'View Bill' }).click();
    await page.waitForURL((u) => u.searchParams.get('bill') === String(bill.id), { timeout: 15000 });
    await billPanel.getByText('Nothing is due on a cancelled bill.').waitFor({ timeout: 15000 });
    await sleep(300);
    const panelText = await billPanel.innerText();
    const rowCancelled = await cancelledOnCard();
    await shot(page, 'c2-bills-panel');
    await billPanel.getByRole('button', { name: 'Close' }).click();
    await page.waitForURL((u) => u.pathname === '/bills' && !u.searchParams.has('bill'), { timeout: 15000 });
    await row.getByRole('button', { name: `History of ${bill.billNumber}` }).click();
    await page.waitForURL((u) => u.searchParams.get('history') === String(bill.id), { timeout: 15000 });
    await historyPanel.getByTestId('bill-history').waitFor({ timeout: 15000 });
    const rowHistory = await historyPanel.getByTestId('bill-history').innerText();
    const panel = panelText.includes(`Billed by ${cashierName}`) && rowCancelled && rowHistory.includes('took a payment')
      && rowHistory.includes('cancelled the bill');

    // No Activity page.
    await page.goto(WEB + '/activity');
    await sleep(1500);
    const noActivityPage = new URL(page.url()).pathname !== '/activity';

    const details = {
      hasActivityLink, header, payment, noPaymentLeft, movedShown, keptWho, whoDid, historyInOrder, editShown, panel, noActivityPage,
      bill: bill.billNumber,
    };
    const correct = !hasActivityLink && header && payment && historyInOrder && editShown && panel && noActivityPage;
    verdict(ID, correct,
      correct
        ? `As the cashier, bill ${bill.billNumber} said who billed it and that it was cancelled; its history panel showed who made it, took payment on it, edited and cancelled it, in order, and that the cancel moved the Rs 20 to ${customer.name}'s lump sum (no payment left on the bill; the lump sum still received by ${ownerName}); both opened by their address and from the bill's row; there's no Activity page.`
        : 'The bill did not show who did what as expected.',
      details);
  } finally {
    await browser.close();
  }
});
