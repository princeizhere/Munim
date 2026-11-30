// CR-A5a-3: on the photo bill's review a matched line's price could be cleared: the total counted it
// as Rs 0, but the line went to the server without a price, which bills it at the catalogue price
// (Rs 100 here), e.g. as debt for the customer the screen showed owing nothing.
//
// The scan answer (POST /bills/parse-image) is faked with page.route.
// Correct behaviour asserted: Save sends no line without a price and says a price is needed.
import { WEB, createFirm, createProduct, launch, newContext, signIn, shot, verdict, run, sleep } from './lib.mjs';

const ID = 'CR-A5a-3';
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=', 'base64');

await run(ID, async () => {
  const f = await createFirm('cra5a3');
  const ghee = await createProduct(f.owner, 'Desi Ghee 1L', 100, 50);
  const scan = [{ parsedName: 'DESI GHEE 1L', quantity: 1, unitPrice: 100, sellingPrice: 100, productId: ghee.id, matchedName: 'Desi Ghee 1L' }];

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await page.route(/\/api\/v1\/bills\/parse-image$/, (route) =>
      route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(scan) }));
    const posts = [];
    page.on('request', (r) => {
      if (r.method() === 'POST' && /\/api\/v1\/bills$/.test(new URL(r.url()).pathname)) posts.push(r.postDataJSON());
    });
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/bills');
    await page.locator('input[type="file"]:not([capture])').first().setInputFiles({ name: 'bill.png', mimeType: 'image/png', buffer: PNG });
    const dialog = page.locator('[role="dialog"]', { hasText: 'Review extracted bill' });
    await dialog.waitFor();
    // The owner clears the price, then pays what the screen says (nothing).
    await dialog.locator('div:has(> label:text-is("Unit Price (Rs.)")) > input').fill('');
    await sleep(200);
    const totalShown = (await dialog.locator('div.flex', { hasText: 'Estimated total' }).last().innerText()).replace(/\s+/g, ' ');
    await dialog.getByRole('button', { name: 'Save Bill' }).click();
    await sleep(1500);
    const errorShown = (await dialog.locator('div.rounded-lg.text-xs').allInnerTexts().catch(() => [])).join(' | ');
    await shot(page, 'cr-a5a-3-photo-bill-blank-price');

    const unpricedSent = posts.some((b) => (b.items ?? []).some((i) => i.unitPrice == null));
    const correct = !unpricedSent && /price/i.test(errorShown);
    verdict(ID, correct,
      correct
        ? `Save with a blank price was refused: "${errorShown}".`
        : `Review showed "${totalShown}" with the price blank; Save ${unpricedSent ? 'sent the line with no price (the server bills it at Rs 100)' : 'sent nothing'}; message "${errorShown}".`,
      { totalShown, posts, errorShown });
  } finally {
    await browser.close();
  }
});
