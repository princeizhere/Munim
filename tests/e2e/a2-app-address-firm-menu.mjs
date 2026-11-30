// A2 (Part A #2): on the app address (multi-host mode) contextFirm() falls back to
// defaultFirm(), so a tab that did NOT come from a firm (no ?firm=) still shows that firm's
// full menu: Billing, Bills… with no "Your firms" link, and Settings pointing at the
// firm's own address.
//
// Setup: an owner with two open firms who last opened firm A (signed in on the base address, the
// only sign-in page since 31 Oct 2026, then chose firm A on the app address's firm chooser, signed
// in there and on firm A by the shared cookie or the hand-over).
// Then fresh tabs (empty sessionStorage, no ?firm=) open <app>/settings and <app>/ (the chooser).
// Correct behaviour asserted: those tabs show the account menu ("Your firms", Staff,
// Settings), no firm pages, and Settings stays on the app address.
import {
  APP_ORIGIN, BASE_DOMAIN, SIGN_IN_ORIGIN, createFirm, hostOrigin, launch, newContext, shot, verdict, run, sleep, rand, sql,
} from './lib.mjs';

const ID = 'A2';
const APP = APP_ORIGIN;

async function sidebar(page) {
  const nav = page.locator('aside.sidebar nav');
  await nav.locator('.nav-item').first().waitFor({ timeout: 20000 });
  await sleep(800);
  return nav.locator('.nav-item').evaluateAll((els) => els.map((e) => ({
    label: e.textContent.trim(),
    href: e.getAttribute('href'),
  })));
}

await run(ID, async () => {
  const f = await createFirm('a2');
  const subB = `v-a2b-${rand()}`;
  await f.admin.post('/admin/owner-firms', {
    ownerEmail: f.email, shopName: `Verify A2 Second ${subB}`, amountReceived: 0, subdomain: subB,
  });
  // Added with nothing received, it runs at once on a 7-day Demo (30 Oct 2026).
  const firms = (await f.owner.get('/auth/me')).firms.map((x) => ({ id: x.id, subdomain: x.subdomain, open: x.open }));
  const firmA = hostOrigin(f.subdomain);

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    // Tab 1: sign in on the base address, then open firm A (as a person would).
    const p1 = await ctx.newPage();
    await p1.goto(SIGN_IN_ORIGIN + '/login');
    await p1.locator('input[type="email"]').fill(f.email);
    await p1.locator('input[type="password"]').fill(f.password);
    await p1.locator('button[type="submit"]').click();
    await p1.waitForURL((u) => u.origin !== SIGN_IN_ORIGIN && !/^\/(auth|login)/.test(u.pathname), { timeout: 30000 });
    await sleep(1500);
    // The chooser, or firm A straight away when it's the last one opened.
    if (new URL(p1.url()).origin === APP) {
      await p1.locator(`a[href^="${firmA}"]`).first().waitFor({ timeout: 20000 });
      await p1.locator(`a[href^="${firmA}"]`).first().click();
    }
    await p1.waitForURL((u) => u.hostname === `${f.subdomain}.${BASE_DOMAIN}` && !/^\/(auth|login)/.test(u.pathname), { timeout: 30000 });
    await p1.locator('aside.sidebar').waitFor();
    await sleep(1000);
    const lastShopId = Number(sql(`select last_shop_id from users where id=${f.ownerId}`));

    // Tab 2: a fresh tab typed straight to the app address's Settings (no ?firm=).
    const p2 = await ctx.newPage();
    await p2.goto(APP + '/settings');
    const navSettings = await sidebar(p2);
    const ctxFirm2 = await p2.evaluate(() => sessionStorage.getItem('munim:context-firm'));
    await shot(p2, 'a2-app-settings-firm-menu');

    // Tab 3: a fresh tab on the chooser.
    const p3 = await ctx.newPage();
    await p3.goto(APP + '/');
    await p3.getByRole('heading', { name: 'Your firms' }).waitFor({ timeout: 20000 });
    const navChooser = await sidebar(p3);
    await shot(p3, 'a2-app-chooser-firm-menu');

    const check = (items) => {
      const labels = items.map((i) => i.label);
      const settings = items.find((i) => i.label === 'Settings');
      return {
        labels,
        hasYourFirms: labels.includes('Your firms'),
        hasFirmPages: labels.some((l) => ['Dashboard', 'Billing', 'Products', 'Bills'].includes(l)),
        settingsHref: settings?.href ?? null,
        settingsOnFirmAddress: !!settings?.href && settings.href.startsWith('http') && !settings.href.startsWith(APP),
      };
    };
    const s = check(navSettings);
    const c = check(navChooser);
    const ok = (x) => x.hasYourFirms && !x.hasFirmPages && !x.settingsOnFirmAddress;
    const details = {
      firms,
      lastShopId,
      firmA: f.subdomain,
      settingsTab: { url: APP + '/settings', contextFirmInSession: ctxFirm2, ...s },
      chooserTab: { url: APP + '/', ...c },
    };
    const correct = ok(s) && ok(c);
    verdict(ID, correct,
      correct
        ? 'Fresh app-address tabs show the account menu with "Your firms" and an app-address Settings link.'
        : `Fresh tab ${APP}/settings (no ?firm=) shows [${s.labels.join(', ')}]: "Your firms" ${s.hasYourFirms ? 'present' : 'missing'}, Settings -> ${s.settingsHref}; chooser tab shows [${c.labels.join(', ')}].`,
      details);
  } finally {
    await browser.close();
  }
});
