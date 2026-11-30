// CR-A5a-4: the photo bill's review stayed editable while its save was on the way: a quantity
// corrected from 1 to 5 during a slow save showed 5, but the bill was saved with 1 and the
// correction was lost when the review closed.
//
// The scan answer is faked with page.route, and POST /bills is held for 2 s.
// Correct behaviour asserted: while saving, the quantity shown stays what was sent.
import { WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep } from './lib.mjs';

const ID = 'CR-A5a-4';
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=', 'base64');

await run(ID, async () => {
  const f = await createFirm('cra5a4');
  const soap = await createProduct(f.owner, 'Lifebuoy Soap', 30, 50);
  const scan = [{ parsedName: 'LIFEBUOY SOAP', quantity: 1, unitPrice: 30, sellingPrice: 30, productId: soap.id, matchedName: 'Lifebuoy Soap' }];

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await page.route(/\/api\/v1\/bills\/parse-image$/, (route) =>
      route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(scan) }));
    let sent = null;
    await page.route(/\/api\/v1\/bills$/, async (route) => {
      if (route.request().method() !== 'POST') return route.continue();
      sent = route.request().postDataJSON();
      await sleep(2000);
      return route.continue();
    });
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/bills');
    await page.locator('input[type="file"]:not([capture])').first().setInputFiles({ name: 'bill.png', mimeType: 'image/png', buffer: PNG });
    const dialog = page.locator('[role="dialog"]', { hasText: 'Review extracted bill' });
    await dialog.waitFor();
    await dialog.locator('div:has(> label:text-is("Paid Amount (Rs.)")) > input').fill('30');
    const qty = dialog.locator('div:has(> label:text-is("Quantity")) input');
    await dialog.getByRole('button', { name: 'Save Bill' }).click();
    await dialog.getByRole('button', { name: /Saving/ }).waitFor({ timeout: 3000 });
    // The correction, made while the save is on the way.
    let typed = true;
    try { await qty.fill('5', { timeout: 1000 }); } catch { typed = false; }
    await sleep(200);
    const shownWhileSaving = await qty.inputValue().catch(() => null);
    await shot(page, 'cr-a5a-4-photo-bill-frozen-while-saving');
    await sleep(2500);

    const sentQty = sent?.items?.[0]?.quantity;
    const correct = sent != null && Number(shownWhileSaving) === Number(sentQty);
    verdict(ID, correct,
      correct
        ? `While saving the quantity stayed ${shownWhileSaving}, as sent (${typed ? 'edit ignored' : 'box locked'}).`
        : `Changed the quantity to 5 while the save was on the way: the screen showed ${shownWhileSaving}, the bill was sent with ${sentQty}.`,
      { typed, shownWhileSaving, sentQty });
  } finally {
    await browser.close();
  }
});
