// B4-1: Settings sections save on their own (2 Nov 2026; this was the "half save" check, where one
// Save Changes sent the profile and the shop together and a failed shop half lost what was typed).
//
// Settings opens one section at a time from its tile (6 Nov 2026). Since 19 Nov 2026 the fields take
// typing at once (no Edit), and a section shows Save and Cancel once something differs from what's
// saved. Business Details is typed in; the shop save is made to fail with page.route (400). Correct
// behaviour asserted:
// - Business Details → Save sends PUT /shop only (no PUT /auth/profile); its error shows in the
//   section, which keeps the typed Shop Phone / Business Address and its Save;
// - My Account (from its tile) → type, Save sends PUT /auth/profile only, and its Save goes away,
//   and Business Details, opened again, still has what was typed and its Save (the profile update
//   doesn't wipe it);
// - Business Details → Save again (no failure now) saves the typed details and its Save goes away;
// - type then Cancel throws the typing away and sends nothing.
import {
  WEB, createFirm, launch, newContext, signIn, shot, verdict, run, sleep,
} from './lib.mjs';

const ID = 'B4-1';

await run(ID, async () => {
  const f = await createFirm('b41');
  // Starting business details.
  await f.owner.put('/shop', { name: f.shopName, address: 'Old Address, MG Road', phone: '9000000001', gstNumber: '' });

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/settings');
    // A tile per section on a large screen; each opens in the side panel, one at a time (6 Nov 2026).
    const openSection = async (id) => {
      await page.getByTestId('settings-tiles').waitFor();
      const open = page.locator('[data-testid^="settings-section-"]');
      if (await open.count() > 0) {
        // The side panel's ✕ (not a toast's).
        await page.locator('div.fixed.inset-0').filter({ has: open }).getByRole('button', { name: 'Close', exact: true }).click();
        await open.first().waitFor({ state: 'detached' });
      }
      await page.getByTestId(`settings-item-${id}`).click();
      await page.getByTestId(`settings-section-${id}`).waitFor();
    };
    const shopPhone = page.locator('#shop-phone');
    const shopAddress = page.locator('#shop-address');
    const myPhone = page.locator('#my-phone');
    await openSection('business');
    await shopPhone.waitFor();
    await sleep(500);
    const initial = { phone: await shopPhone.inputValue(), address: await shopAddress.inputValue() };
    let editableAtFirst = await shopPhone.isEditable();
    const saveShown = async (section) => (await page.getByRole('button', { name: `Save ${section}` }).count()) > 0;

    // Every profile and shop save the page sends.
    const puts = [];
    page.on('request', (q) => {
      const path = new URL(q.url()).pathname;
      if (q.method() === 'PUT' && (path === '/api/v1/shop' || path === '/api/v1/auth/profile')) puts.push(path);
    });

    // Business Details opened and typed in.
    const typed = { phone: '9111122222', address: 'New Godown, Siyaganj, Indore', personalPhone: '9876501234' };
    await shopPhone.fill(typed.phone);
    await shopAddress.fill(typed.address);

    // The shop save fails (as a validation error or a dropped request would).
    let failShop = true;
    await page.route('**/api/v1/shop', async (route) => {
      if (route.request().method() !== 'PUT' || !failShop) return route.continue();
      await route.fulfill({ status: 400, contentType: 'application/json', body: JSON.stringify({ status: 400, error: 'Simulated shop save failure (e2e)' }) });
    });
    await page.getByRole('button', { name: 'Save Business Details' }).click();
    const businessError = await page.getByRole('alert').filter({ hasText: 'Simulated shop save failure (e2e)' })
      .waitFor({ timeout: 5000 }).then(() => true, () => false);
    await sleep(400);
    const afterFail = {
      puts: [...puts], phone: await shopPhone.inputValue(), address: await shopAddress.inputValue(),
      stillEditing: await saveShown('Business Details'),
    };
    await shot(page, 'b4-1-settings-shop-failed');

    // My Account (its own tile) → Edit, type, Save: the profile only.
    await openSection('account');
    await myPhone.waitFor();
    editableAtFirst = editableAtFirst && (await myPhone.isEditable());
    await myPhone.fill(typed.personalPhone);
    // A new phone number needs the current password (since 30 Oct 2026).
    await page.locator('#my-current-password').fill(f.password);
    const [profileResp] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/v1/auth/profile') && r.request().method() === 'PUT'),
      page.getByRole('button', { name: 'Save My Account' }).click(),
    ]);
    await page.getByRole('button', { name: 'Save My Account' }).waitFor({ state: 'hidden', timeout: 5000 }).catch(() => {});
    await sleep(400);
    const personalSaved = !(await saveShown('My Account'));
    // Business Details again: still being edited, with what was typed (the profile update didn't wipe it).
    await openSection('business');
    await shopPhone.waitFor();
    const afterProfile = {
      status: profileResp.status(), puts: [...puts], phone: await shopPhone.inputValue(), address: await shopAddress.inputValue(),
      businessStillEditing: await saveShown('Business Details'), personalSaved,
    };

    // Business Details → Save again, the shop save working now.
    failShop = false;
    const [shopResp] = await Promise.all([
      page.waitForResponse((r) => r.url().includes('/api/v1/shop') && r.request().method() === 'PUT'),
      page.getByRole('button', { name: 'Save Business Details' }).click(),
    ]);
    await page.getByRole('button', { name: 'Save Business Details' }).waitFor({ state: 'hidden', timeout: 5000 }).catch(() => {});
    await sleep(400);
    const serverShop = (await f.owner.get('/auth/me')).selectedFirm;
    const afterSave = { status: shopResp.status(), businessSaved: !(await saveShown('Business Details')), phone: await shopPhone.inputValue() };

    // Type, Cancel: back to the saved value, nothing sent.
    const putsBeforeCancel = puts.length;
    await shopPhone.fill('9333344444');
    await page.getByRole('button', { name: 'Cancel editing Business Details' }).click();
    await sleep(300);
    const afterCancel = { phone: await shopPhone.inputValue(), noSave: !(await saveShown('Business Details')), sent: puts.length - putsBeforeCancel };
    await shot(page, 'b4-1-settings-per-section');

    const details = {
      initialFields: initial, editableAtFirst, typed, businessError, afterFail, afterProfile, afterSave, afterCancel,
      serverShopAfter: { phone: serverShop?.phone, address: serverShop?.address },
    };
    const correct = editableAtFirst && businessError
      && afterFail.puts.join(',') === '/api/v1/shop' && afterFail.phone === typed.phone && afterFail.address === typed.address
      && afterFail.stillEditing
      && afterProfile.status === 200 && afterProfile.puts.join(',') === '/api/v1/shop,/api/v1/auth/profile'
      && afterProfile.phone === typed.phone && afterProfile.address === typed.address
      && afterProfile.businessStillEditing && afterProfile.personalSaved
      && afterSave.status === 200 && afterSave.businessSaved && afterSave.phone === typed.phone
      && serverShop?.phone === typed.phone && serverShop?.address === typed.address
      && afterCancel.phone === typed.phone && afterCancel.noSave && afterCancel.sent === 0;
    verdict(ID, correct,
      correct
        ? 'Each section saved on its own: the failed shop save kept its typing and error in Business Details, the profile saved alone, and Cancel sent nothing.'
        : 'The Settings sections did not save independently as expected (see details).',
      details);
  } finally {
    await browser.close();
  }
});
