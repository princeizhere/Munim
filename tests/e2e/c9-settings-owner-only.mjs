// C9: settings are the Owner's alone (decided 27 Oct 2026).
//
// Only the Owner may change a firm's settings: its details and logo, its godowns and its online
// catalogue. (Its web address is set when the firm is created: the Owner sees it, to copy, but
// can't change it, since 29 Oct 2026.) The server enforces it, not only the app. Correct
// behaviour asserted:
// - (a) through the API, a Manager is refused (403) every settings write (and the catalogue
//   settings read), and the firm is unchanged afterwards;
// - (b) the Manager's Settings page has their own details only, with no tiles (6 Nov 2026), even at
//   ?section=business: no Business Details, Bills, Warehouses, Online Catalogue or web address;
// - (c) the Owner's Settings page has a tile for each (6 Nov 2026): Business details, Bills, Godowns,
//   Online catalogue, then My account last; each tile opens its section in the side panel with
//   ?section=<id>, and closing it goes back to the tiles; the web address with Copy and no Change, and
//   the Owner can save a change to the firm (Business Details → Edit, then its Save; read-only before
//   and after, since 2 Nov 2026).
import crypto from 'node:crypto';
import { API, Api, createFirm, launch, newContext, rand, run, shot, signIn, sleep, verdict, WEB } from './lib.mjs';

const ID = 'C9';

/** The status the server answered `api` with. */
async function status(api, method, url, body) {
  try {
    await api.req(method, url, body, { okStatuses: [403] });
    return 403;
  } catch (err) {
    return Number(/ -> (\d+):/.exec(err.message)?.[1] ?? 0);
  }
}

/** POST /media/shop-logo as `api`, with a tiny PNG: the status. */
async function logoUpload(api) {
  const png = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0]);
  const form = new FormData();
  form.append('file', new Blob([png], { type: 'image/png' }), 'logo.png');
  const res = await fetch(API + '/api/v1/media/shop-logo', {
    method: 'POST', headers: { Cookie: api.cookie, 'X-Shop-Id': String(api.shopId) }, body: form,
  });
  return res.status;
}

/** The owner's Settings tiles in order (6 Nov 2026; WhatsApp only when it's set up, so not in this run), each
 *  with its section's heading. */
const TILES = [['business', 'Business Details'], ['bills', 'Bills'], ['godowns', 'Warehouses'], ['catalogue', 'Online Catalogue'], ['account', 'My Account']];
async function tileOrder(page) {
  return page.locator('[data-testid^="settings-item-"]').evaluateAll((els) => els.map((e) => e.dataset.testid.slice('settings-item-'.length)));
}

/** Which settings sections the open Settings page shows. */
async function sections(page) {
  const has = async (name) => await page.getByRole('heading', { name, exact: true }).count() > 0;
  return {
    personal: await has('Personal Information'),
    business: await has('Business Details'),
    warehouses: await has('Warehouses'),
    catalogue: await has('Online Catalogue'),
    shopName: await page.locator('#shop-name').count() > 0,
    webAddress: await page.locator('#shop-web-address').count() > 0,
    bills: await page.locator('#shop-upi-id').count() > 0,
    tiles: await page.locator('[data-testid="settings-tiles"], [data-testid="settings-menu"], [data-testid^="settings-item-"]').count() > 0,
  };
}

await run(ID, async () => {
  const f = await createFirm('c9');
  const r = rand();
  const managerName = `Meena ${r}`;
  const managerEmail = `manager-c9-${r}@verify.test`;
  const managerPassword = 'Mgr-' + crypto.randomBytes(5).toString('hex');
  await f.owner.post('/people', {
    name: managerName, email: managerEmail, password: managerPassword, firms: [{ shopId: f.shopId, role: 'MANAGER' }],
  });
  const manager = new Api(f.shopId);
  await manager.login(managerEmail, managerPassword);

  // The owner's starting settings: details, two godowns, the catalogue off.
  await f.owner.put('/shop', { name: f.shopName, address: 'MG Road, Indore', phone: '9000000001', gstNumber: '' });
  const godown = await f.owner.post('/warehouses', { name: `Main ${r}` });
  const spare = await f.owner.post('/warehouses', { name: `Spare ${r}` });
  const firmBefore = async () => JSON.stringify({
    firm: (({ name, phone, address, subdomain, logoUrl }) => ({ name, phone, address, subdomain, logoUrl }))(
      (await f.owner.get('/auth/me')).selectedFirm ?? {}),
    warehouses: (await f.owner.get('/warehouses')).map((w) => [w.id, w.name, w.isDefault, w.active]),
    catalogue: await f.owner.get('/catalogue/settings'),
  });
  const before = await firmBefore();

  // (a) Every settings write, as the manager.
  const refused = {
    'PUT /shop': await status(manager, 'PUT', '/shop', { name: `Taken ${r}`, phone: '9111111111' }),
    'POST /media/shop-logo': await logoUpload(manager),
    'DELETE /media/shop-logo': await status(manager, 'DELETE', '/media/shop-logo'),
    'POST /warehouses': await status(manager, 'POST', '/warehouses', { name: `Back room ${r}` }),
    'PUT /warehouses/{id}': await status(manager, 'PUT', `/warehouses/${godown.id}`, { name: `Renamed ${r}` }),
    'PATCH /warehouses/{id}/default': await status(manager, 'PATCH', `/warehouses/${spare.id}/default`),
    'PATCH /warehouses/{id}/active': await status(manager, 'PATCH', `/warehouses/${spare.id}/active`, { active: false }),
    'GET /catalogue/settings': await status(manager, 'GET', '/catalogue/settings'),
    'PUT /catalogue/settings': await status(manager, 'PUT', '/catalogue/settings', { enabled: true }),
  };
  const allRefused = Object.values(refused).every((s) => s === 403);
  const unchanged = (await firmBefore()) === before;

  const browser = await launch();
  try {
    // (b) The manager's Settings page.
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, managerEmail, managerPassword);
    // Their own account only, with no tiles (6 Nov 2026), even when the address names a firm's section.
    await page.goto(`${WEB}/settings?section=business`);
    await page.getByRole('heading', { name: 'Personal Information' }).waitFor({ timeout: 15000 });
    await sleep(1500); // the profile has answered: nothing more appears
    const managerSees = await sections(page);
    const managerOk = managerSees.personal && !managerSees.business && !managerSees.warehouses
      && !managerSees.catalogue && !managerSees.shopName && !managerSees.webAddress && !managerSees.bills && !managerSees.tiles;
    await shot(page, 'c9-manager-settings');
    await ctx.close();

    // (c) The owner's Settings page, and a change saved.
    const ownerCtx = await newContext(browser);
    const ownerPage = await ownerCtx.newPage();
    await signIn(ownerPage, f.email, f.password);
    await ownerPage.goto(`${WEB}/settings`);
    // A tile per section on a large screen (6 Nov 2026), the firm's first and the Owner's own account last.
    await ownerPage.getByTestId('settings-tiles').waitFor({ timeout: 15000 });
    await ownerPage.getByTestId('settings-item-account').waitFor({ timeout: 15000 });
    const ownerOrder = await tileOrder(ownerPage);
    const orderOk = ownerOrder.join(',') === TILES.map(([id]) => id).join(',');
    // Each tile opens its section in the side panel (?section=<id>), and closing it goes back to the tiles.
    const ownerSees = { shopName: false, webAddress: false };
    const opened = {};
    for (const [id, heading] of TILES) {
      await ownerPage.getByTestId(`settings-item-${id}`).click();
      const sec = ownerPage.getByTestId(`settings-section-${id}`);
      const shown = await sec.getByRole('heading', { name: heading, exact: true }).waitFor({ timeout: 15000 }).then(() => true, () => false);
      const url = new URL(ownerPage.url()).searchParams.get('section');
      if (id === 'business') {
        ownerSees.shopName = await sec.locator('#shop-name').count() > 0;
        ownerSees.webAddress = await sec.locator('#shop-web-address').count() > 0;
      }
      await ownerPage.getByRole('button', { name: 'Close', exact: true }).click();
      const closed = await sec.waitFor({ state: 'detached', timeout: 5000 }).then(() => true, () => false)
        && await ownerPage.getByTestId('settings-tiles').isVisible() && !new URL(ownerPage.url()).searchParams.has('section');
      opened[id] = { shown, url, closed };
      ownerSees[id] = shown && url === id && closed;
    }
    await ownerPage.getByTestId('settings-item-business').click();
    await ownerPage.locator('#shop-name').waitFor({ timeout: 15000 });
    // The web address can be copied, not changed.
    const webAddressButtons = await ownerPage.locator('div:has(> #shop-web-address) button').allInnerTexts();
    const noWebAddressChange = webAddressButtons.map((t) => t.trim()).join(',') === 'Copy';
    // Read-only until the section's Edit (2 Nov 2026); its own Save sends only it, and it's read-only again after.
    const readOnlyBefore = !(await ownerPage.locator('#shop-phone').isEditable());
    await ownerPage.getByRole('button', { name: 'Edit Business Details' }).click();
    await ownerPage.locator('#shop-phone').fill('9222233333');
    const [shopSave] = await Promise.all([
      ownerPage.waitForResponse((res) => res.url().includes('/api/v1/shop') && res.request().method() === 'PUT', { timeout: 15000 }),
      ownerPage.getByRole('button', { name: 'Save Business Details' }).click(),
    ]);
    await sleep(500);
    const readOnlyAfter = !(await ownerPage.locator('#shop-phone').isEditable());
    const savedPhone = (await f.owner.get('/auth/me')).selectedFirm?.phone;
    const ownerOk = Object.values(ownerSees).every(Boolean) && orderOk && noWebAddressChange
      && shopSave.status() === 200 && savedPhone === '9222233333' && readOnlyBefore && readOnlyAfter;
    await shot(ownerPage, 'c9-owner-settings');

    const details = {
      refused, allRefused, unchanged, managerSees, ownerSees, ownerOrder, opened, webAddressButtons,
      ownerShopSave: shopSave.status(), savedPhone, readOnlyBefore, readOnlyAfter,
    };
    const correct = allRefused && unchanged && managerOk && ownerOk;
    verdict(ID, correct,
      correct
        ? 'The manager was refused every settings change through the API and saw no business settings in the app; the owner saw them all and saved a change.'
        : 'Settings were not the Owner\'s alone as expected.',
      details);
  } finally {
    await browser.close();
  }
});
