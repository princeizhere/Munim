// CR-A5a-5: the photo bill's total rounded each row on its own, but the server adds up rows of one
// product at one price first: 4 rows of 0.5 at Rs 19.99 showed Rs 40.00 while the bill comes to
// Rs 39.98, so paying the total shown was refused as more than the bill.
//
// The scan answer is faked with page.route.
// Correct behaviour asserted: the review's total is Rs 39.98.
import { WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep } from './lib.mjs';

const ID = 'CR-A5a-5';
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=', 'base64');

await run(ID, async () => {
  const f = await createFirm('cra5a5');
  const dal = await createProduct(f.owner, 'Toor Dal Loose', 19.99, 50, { unit: 'KG' });
  const row = { parsedName: 'TOOR DAL', quantity: 0.5, unitPrice: 19.99, sellingPrice: 19.99, productId: dal.id, matchedName: 'Toor Dal Loose' };
  const scan = [row, row, row, row];

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await page.route(/\/api\/v1\/bills\/parse-image$/, (route) =>
      route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(scan) }));
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/bills');
    await page.locator('input[type="file"]:not([capture])').first().setInputFiles({ name: 'bill.png', mimeType: 'image/png', buffer: PNG });
    const dialog = page.locator('[role="dialog"]', { hasText: 'Review extracted bill' });
    await dialog.waitFor();
    await sleep(300);
    const totalShown = (await dialog.locator('div.flex', { hasText: 'Estimated total' }).last().innerText()).replace(/\s+/g, ' ').trim();
    await shot(page, 'cr-a5a-5-photo-bill-merged-total');

    const correct = /Rs\. 39\.98$/.test(totalShown);
    verdict(ID, correct,
      correct
        ? 'Four 0.5 rows at Rs 19.99 total Rs 39.98, as the server bills them.'
        : `Four 0.5 rows at Rs 19.99 showed "${totalShown}"; the server bills Rs 39.98.`,
      { totalShown, expected: 'Rs. 39.98' });
  } finally {
    await browser.close();
  }
});
