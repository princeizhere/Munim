// C8: what's behind a dialog, side panel, drawer or sheet is dimmed and blurred (27 Oct 2026).
//
// Checked at a point on the backdrop, outside the panel: the element there (or the overlay it
// sits in) has a backdrop-filter blur, covers most of the screen and dims what's behind it.
// Correct behaviour asserted:
// - with nothing open, that point isn't blurred (so the check can tell the difference);
// - on a computer: Customers' New Customer dialog and Payment History panel, Suppliers' Payment
//   History panel, Products' History panel and its Delete confirmation;
// - on a phone: the menu drawer and the firm list's bottom sheet (the owner gets a second firm
//   first: with one firm the name is a plain label and opens nothing).
import { createCustomer, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, verdict, WEB } from './lib.mjs';

const ID = 'C8';

/**
 * The backdrop at (x, y) (negative: from the right or bottom edge): the nearest element there, or
 * above it, that blurs what's behind it over at least half the screen. Null if there's none.
 */
async function blurAt(page, x, y) {
  await sleep(400); // past the opening animation
  return page.evaluate(([px, py]) => {
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    let el = document.elementFromPoint(px < 0 ? vw + px : px, py < 0 ? vh + py : py);
    for (; el && el !== document.body; el = el.parentElement) {
      const cs = getComputedStyle(el);
      const filter = cs.backdropFilter || cs.webkitBackdropFilter || '';
      const r = el.getBoundingClientRect();
      if (/blur\(/.test(filter) && r.width * r.height >= vw * vh * 0.5) {
        const bg = cs.backgroundColor;
        return { filter, background: bg, dimmed: bg !== 'transparent' && bg !== 'rgba(0, 0, 0, 0)', className: String(el.className).slice(0, 120) };
      }
    }
    return null;
  }, [x, y]);
}

/** Opens the row's panel with `button` (its accessible name) for the row showing `text`. */
async function openRow(page, text, button) {
  const row = page.locator('div', { hasText: text }).filter({ has: page.getByRole('button', { name: button }) }).last();
  await row.getByRole('button', { name: button }).click();
}

await run(ID, async () => {
  const f = await createFirm('c8');
  const r = rand();
  const productName = `Atta ${r}`;
  const customerName = `Ram Traders ${r}`;
  const supplierName = `Salt Co ${r}`;
  await createProduct(f.owner, productName, 50, 20);
  await createCustomer(f.owner, customerName);
  await f.owner.post('/suppliers', { name: supplierName });

  const seen = {};
  const browser = await launch();
  try {
    // ── On a computer ──
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.locator('nav a').first().waitFor({ timeout: 15000 });

    await page.goto(`${WEB}/customers`);
    await page.getByText(customerName).first().waitFor({ timeout: 15000 });
    seen.nothingOpen = await blurAt(page, 8, -8);
    await page.getByRole('button', { name: 'New Customer' }).click();
    await page.getByRole('dialog').waitFor({ timeout: 10000 });
    seen.newCustomer = await blurAt(page, 8, -8);
    await shot(page, 'c8-new-customer');

    await page.goto(`${WEB}/customers`);
    await openRow(page, customerName, 'Payment History');
    await page.getByRole('heading', { name: 'Payment History' }).waitFor({ timeout: 10000 });
    seen.customerPaymentHistory = await blurAt(page, 8, -8);
    await shot(page, 'c8-customer-payment-history');

    await page.goto(`${WEB}/suppliers`);
    await openRow(page, supplierName, 'Payment History');
    await page.getByRole('heading', { name: 'Payment History' }).waitFor({ timeout: 10000 });
    seen.supplierPaymentHistory = await blurAt(page, 8, -8);
    await shot(page, 'c8-supplier-payment-history');

    await page.goto(`${WEB}/products`);
    await page.getByRole('button', { name: `History of ${productName}` }).click();
    await page.getByText('Added by', { exact: false }).first().waitFor({ timeout: 10000 });
    seen.productHistory = await blurAt(page, 8, -8);
    await shot(page, 'c8-product-history');

    await page.goto(`${WEB}/products`);
    await page.getByRole('button', { name: `Delete ${productName}` }).click();
    await page.getByRole('dialog').waitFor({ timeout: 10000 });
    seen.deleteProduct = await blurAt(page, 8, -8);
    await shot(page, 'c8-delete-product');
    await ctx.close();

    // ── On a phone ──
    // The firm list opens only with two or more firms.
    const sub2 = `v-c8b-${r}`;
    await f.admin.post('/admin/owner-firms', {
      ownerEmail: f.email, shopName: `Verify C8 Second ${r}`, amountReceived: 0, subdomain: sub2,
    });
    // Added with nothing received, it runs at once on a 7-day Demo (30 Oct 2026).
    const phoneCtx = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const phone = await phoneCtx.newPage();
    await signIn(phone, f.email, f.password);
    await phone.getByRole('button', { name: 'Open menu' }).waitFor({ timeout: 15000 });
    seen.phoneNothingOpen = await blurAt(phone, -8, -8);
    await phone.getByRole('button', { name: 'Open menu' }).click();
    seen.phoneDrawer = await blurAt(phone, -8, -8);
    await shot(phone, 'c8-phone-drawer');

    await phone.reload();
    await phone.locator('.topbar .user-chip').click();
    await phone.getByRole('menu', { name: 'Switch firm' }).waitFor({ timeout: 10000 });
    seen.phoneFirmSheet = await blurAt(phone, -8, 100);
    await shot(phone, 'c8-phone-firm-sheet');
    await phoneCtx.close();

    const opened = Object.entries(seen).filter(([k]) => !/NothingOpen$|^nothingOpen$/.test(k));
    const notBlurred = opened.filter(([, v]) => !v || !v.dimmed).map(([k]) => k);
    const correct = seen.nothingOpen === null && seen.phoneNothingOpen === null && notBlurred.length === 0;
    verdict(ID, correct,
      correct
        ? `All ${opened.length} overlays dim and blur what's behind them; with nothing open the page isn't blurred.`
        : `Not dimmed and blurred: ${notBlurred.join(', ') || 'none'}; blurred with nothing open: ${seen.nothingOpen !== null || seen.phoneNothingOpen !== null}.`,
      seen);
  } finally {
    await browser.close();
  }
});
