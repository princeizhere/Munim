// C34 (2 Nov 2026): someone signed in who opens the landing page (`/`) goes straight on into the app,
// where Log in would take them, without the landing page showing first; signed out, or with a session
// that has ended, `/` is the landing page as before. The policy pages stay open while signed in.
//
// Correct behaviour asserted, on one host (127.0.0.1, as in local development) and with an address per
// firm (the base address, in whichever mode the servers run: the hand-over on *.localhost, or a shared
// cookie with E2E_BASE_DOMAIN=lvh.me E2E_COOKIE_DOMAIN=lvh.me):
//   1. Signed out: `/` shows the landing page and stays there.
//   2. Signed in: `/` goes into the app (the owner's first page; the admin console for the platform
//      admin), and the landing page is never put on the screen on the way. With an address per firm
//      also when the firm's own address has no session yet (hand-over mode: it signs in through the
//      base address, as Log in does).
//   3. Logging out lands on the landing page, which stays (no bounce back into the app), also after a
//      reload; Back then goes to the sign-in, never into the app.
//   4. A cleared session (no cookie) or an expired one (the same session's token, its end in the past,
//      signed with this server's key): `/` shows the landing page, and Log in shows the sign-in form.
//   5. Signed in: /pricing (and the other policy pages) still show, with no move into the app.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import {
  BASE_DOMAIN, DIR, SIGN_IN_ORIGIN, WEB, createFirm, hostOrigin, launch, newContext, run, shot, signIn,
  sleep, until, verdict,
} from './lib.mjs';

const ID = 'C34';
const SECRETS = JSON.parse(fs.readFileSync(path.join(DIR, 'run', 'secrets.json'), 'utf8'));
const POLICY_PATHS = ['/pricing', '/terms', '/privacy', '/refund-policy', '/shipping-policy', '/contact'];
/** How long `/` is watched after it settles, for a late move. */
const STAY_MS = 3000;

/**
 * A context whose pages report each landing page put on the screen (`.lp-root`), and the splash,
 * with the address at that moment and the step the check is on (`ctx.step`).
 */
async function watchedContext(browser, seen, step) {
  const ctx = await newContext(browser);
  ctx.step = step;
  await ctx.exposeFunction('__c34seen', (kind, href) => { seen.push({ step: ctx.step, kind, href }); });
  await ctx.addInitScript(() => {
    let landing = null;
    let splash = null;
    const report = (kind) => {
      try { window.__c34seen(kind, location.href); } catch { /* binding not there yet */ }
    };
    new MutationObserver(() => {
      const lp = document.querySelector('.lp-root');
      if (lp && lp !== landing) { landing = lp; report('landing'); }
      const sp = document.querySelector('[role="status"][aria-label="Loading Munim"]');
      if (sp && sp !== splash) { splash = sp; report('splash'); }
    }).observe(document, { childList: true, subtree: true });
  });
  return ctx;
}

const landingIn = (seen, step) => seen.filter((e) => e.step === step && e.kind === 'landing').map((e) => e.href);
const splashIn = (seen, step) => seen.some((e) => e.step === step && e.kind === 'splash');

/** The app's sidebar with its links (the loading skeleton has none) on `origin` + `pathname`. */
async function inApp(page, origin, pathname, timeout = 30000) {
  return until(async () => {
    try {
      const u = new URL(page.url());
      return u.origin === origin && u.pathname === pathname && (await page.locator('aside.sidebar nav a').count()) > 0;
    } catch {
      return false; // between page loads
    }
  }, timeout, `the app at ${origin}${pathname}`).then(() => true, () => false);
}

/** The admin console on `origin`. */
async function inConsole(page, origin, timeout = 30000) {
  return until(async () => {
    try {
      const u = new URL(page.url());
      return u.origin === origin && u.pathname === '/admin' && (await page.getByRole('link', { name: /Merchants/ }).count()) > 0;
    } catch {
      return false;
    }
  }, timeout, `the admin console at ${origin}`).then(() => true, () => false);
}

/** The landing page on `origin` at `/`, still there STAY_MS later. */
async function staysOnLanding(page, origin) {
  const shown = await page.locator('.lp-root').waitFor({ timeout: 20000 }).then(() => true, () => false);
  await sleep(STAY_MS);
  const u = new URL(page.url());
  const still = u.origin === origin && u.pathname === '/' && (await page.locator('.lp-root').isVisible().catch(() => false));
  return { ok: shown && still, at: page.url() };
}

/** Log in on the landing page's top bar shows the sign-in form on `origin`/login. */
async function logInShowsForm(page, origin) {
  await page.locator('.lp-nav').getByRole('link', { name: 'Log in' }).click();
  const form = await page.locator('input[type="email"]').waitFor({ timeout: 20000 }).then(() => true, () => false);
  const u = new URL(page.url());
  return { ok: form && u.origin === origin && u.pathname === '/login', at: page.url() };
}

const hintOf = (page) => page.evaluate(() => localStorage.getItem('munim:signed-in'));

/** The session cookie this context sends to `origin`. */
async function jwtCookie(ctx, origin) {
  return (await ctx.cookies(origin)).find((c) => c.name === 'jwt');
}

/** The same token with another end (`exp`, seconds), signed with this server's key as the server signs them. */
function withExpiry(token, exp) {
  const [h, p] = token.split('.');
  const header = JSON.parse(Buffer.from(h, 'base64url').toString());
  const payload = { ...JSON.parse(Buffer.from(p, 'base64url').toString()), exp };
  const alg = { HS256: 'sha256', HS384: 'sha384', HS512: 'sha512' }[header.alg];
  if (!alg) throw new Error(`Unexpected token algorithm ${header.alg}`);
  const body = `${h}.${Buffer.from(JSON.stringify(payload)).toString('base64url')}`;
  return `${body}.${crypto.createHmac(alg, Buffer.from(SECRETS.jwtSecret, 'base64')).update(body).digest('base64url')}`;
}

/** GET /auth/me's status with this token, asked on `origin` as the page asks it. */
async function meStatus(origin, token) {
  const res = await fetch(`${origin}/api/v1/auth/me`, { headers: { Cookie: `jwt=${token}`, Accept: 'application/json' } });
  return res.status;
}

/**
 * Replaces this context's session cookie for `origin` with the same session's token, ended a minute
 * ago. Checked first: the same token re-signed with a later end still signs in, so it's the end the
 * server refuses, not the signature.
 */
async function expireSession(ctx, origin) {
  const cookie = await jwtCookie(ctx, origin);
  if (!cookie) throw new Error(`No session cookie for ${origin}`);
  const now = Math.floor(Date.now() / 1000);
  const later = await meStatus(origin, withExpiry(cookie.value, now + 3600));
  const ended = await meStatus(origin, withExpiry(cookie.value, now - 60));
  if (later !== 200 || ended !== 401) throw new Error(`Re-signed tokens: later end -> ${later}, past end -> ${ended} (want 200, 401)`);
  await ctx.addCookies([{ ...cookie, value: withExpiry(cookie.value, now - 60) }]);
  return { laterEnd: later, pastEnd: ended };
}

await run(ID, async () => {
  const f = await createFirm('c34');
  const problems = [];
  const seen = [];
  const details = { firm: f.subdomain, plain: { origin: WEB }, hosts: { mode: BASE_DOMAIN === 'localhost' ? 'hand-over (*.localhost)' : `shared cookie (${BASE_DOMAIN})`, base: SIGN_IN_ORIGIN } };
  const browser = await launch();
  try {
    // ════════════ One host (127.0.0.1: FOREIGN to the server) ════════════
    const P = details.plain;
    {
      // 1. Signed out.
      const ctx = await watchedContext(browser, seen, 'p1');
      const page = await ctx.newPage();
      await page.goto(WEB + '/');
      const r = await staysOnLanding(page, WEB);
      P.signedOut = r;
      if (!r.ok) problems.push(`one host (1): signed out, / ended on ${r.at} without the landing page`);
      await shot(page, 'c34-p1-signed-out-landing');
      await ctx.close();
    }
    {
      const ctx = await watchedContext(browser, seen, 'p-sign-in');
      const page = await ctx.newPage();
      await signIn(page, f.email, f.password, WEB);
      const firstPage = new URL(page.url()).pathname;
      P.signedInLandsOn = firstPage;

      // 2. Signed in: a new tab on `/`.
      ctx.step = 'p2';
      const p2 = await ctx.newPage();
      await p2.goto(WEB + '/');
      const went = await inApp(p2, WEB, firstPage);
      P.signedIn = { endedOn: p2.url(), landingShown: landingIn(seen, 'p2'), splashShown: splashIn(seen, 'p2'), hint: await hintOf(p2) };
      if (!went) problems.push(`one host (2): signed in, / ended on ${p2.url()}, not ${firstPage}`);
      if (P.signedIn.landingShown.length) problems.push(`one host (2): the landing page showed on the way (${P.signedIn.landingShown.join(', ')})`);
      await shot(p2, 'c34-p2-signed-in-into-app');

      // 2b. Signed in without the mark (a browser that signed in before it existed): still on into the app.
      ctx.step = 'p2b';
      await p2.evaluate(() => { localStorage.removeItem('munim:signed-in'); localStorage.removeItem('munim:me'); });
      const p2b = await ctx.newPage();
      await p2b.goto(WEB + '/');
      const wentB = await inApp(p2b, WEB, firstPage);
      P.signedInNoMark = { endedOn: p2b.url(), landingShownFirst: landingIn(seen, 'p2b').length > 0 };
      if (!wentB) problems.push(`one host (2b): signed in without the mark, / ended on ${p2b.url()}`);
      await p2b.close();

      // 5. Signed in: the policy pages stay.
      ctx.step = 'p5';
      P.policyPages = {};
      for (const p of POLICY_PATHS) {
        await p2.goto(WEB + p);
        const heading = await p2.locator('.lg-root h1').waitFor({ timeout: 15000 }).then(() => true, () => false);
        await sleep(p === '/pricing' ? STAY_MS : 500);
        const u = new URL(p2.url());
        const ok = heading && u.pathname === p;
        P.policyPages[p] = ok ? 'shown' : `ended on ${p2.url()}`;
        if (!ok) problems.push(`one host (5): signed in, ${p} ended on ${p2.url()}`);
        if (p === '/pricing') await shot(p2, 'c34-p5-signed-in-pricing');
      }

      // 3. Logout from the app: the landing page, and it stays. Back: the sign-in, not the app.
      ctx.step = 'p3';
      await p2.goto(WEB + '/');
      await inApp(p2, WEB, firstPage);
      await p2.locator('aside.sidebar nav a[href="/customers"]').click();
      await p2.waitForURL((u) => u.pathname === '/customers', { timeout: 15000 });
      await p2.locator('.sidebar-foot').getByRole('button', { name: 'Logout' }).click();
      await p2.waitForURL((u) => u.pathname === '/', { timeout: 20000 });
      const stay = await staysOnLanding(p2, WEB);
      const hintAfter = await hintOf(p2);
      await p2.reload();
      const afterReload = await staysOnLanding(p2, WEB);
      await shot(p2, 'c34-p3-after-logout');
      await p2.goBack();
      const back = await p2.locator('input[type="email"]').waitFor({ timeout: 15000 }).then(() => true, () => false);
      await sleep(1000);
      const backAt = new URL(p2.url());
      const backInApp = (await p2.locator('aside.sidebar nav a').count()) > 0;
      P.logout = { endedOn: stay.at, stayed: stay.ok, markAfter: hintAfter, afterReload: afterReload.ok, back: p2.url() };
      if (!stay.ok) problems.push(`one host (3): after logout ended on ${stay.at}, not the landing page (or it didn't stay)`);
      if (hintAfter !== null) problems.push(`one host (3): the signed-in mark was still there after logout (${hintAfter})`);
      if (!afterReload.ok) problems.push(`one host (3): reloading / after logout ended on ${afterReload.at}`);
      if (!back || backAt.pathname !== '/login' || backInApp) problems.push(`one host (3): Back after logout ended on ${p2.url()}${backInApp ? ' in the app' : ''}`);
      await ctx.close();
    }
    for (const kind of ['cleared', 'expired']) {
      // 4. The session gone (cookie cleared) or ended (expired token), the mark still there.
      const ctx = await watchedContext(browser, seen, `p4-${kind}`);
      const page = await ctx.newPage();
      await signIn(page, f.email, f.password, WEB);
      const markBefore = await hintOf(page);
      let token = null;
      if (kind === 'cleared') await ctx.clearCookies();
      else token = await expireSession(ctx, WEB);
      await page.goto(WEB + '/');
      const r = await staysOnLanding(page, WEB);
      const markAfter = await hintOf(page);
      const login = await logInShowsForm(page, WEB);
      P[`session${kind[0].toUpperCase()}${kind.slice(1)}`] = { markBefore: !!markBefore, token, landing: r, markAfter, logIn: login };
      if (!markBefore) problems.push(`one host (4, ${kind}): no signed-in mark after signing in`);
      if (!r.ok) problems.push(`one host (4, ${kind}): / ended on ${r.at}, not the landing page`);
      if (markAfter !== null) problems.push(`one host (4, ${kind}): the mark stayed after the check said signed out`);
      if (!login.ok) problems.push(`one host (4, ${kind}): Log in ended on ${login.at} without the sign-in form`);
      if (kind === 'expired') await shot(page, 'c34-p4-expired-log-in-form');
      await ctx.close();
    }
    {
      // 2, the platform admin: `/` opens the admin console.
      const ctx = await watchedContext(browser, seen, 'p2-admin');
      const page = await ctx.newPage();
      await signIn(page, SECRETS.adminEmail, SECRETS.adminPassword, WEB);
      ctx.step = 'p2-admin-root';
      const p = await ctx.newPage();
      await p.goto(WEB + '/');
      const ok = await inConsole(p, WEB);
      P.admin = { endedOn: p.url(), landingShown: landingIn(seen, 'p2-admin-root') };
      if (!ok) problems.push(`one host (2, admin): / ended on ${p.url()}, not /admin`);
      if (P.admin.landingShown.length) problems.push('one host (2, admin): the landing page showed on the way');
      await ctx.close();
    }

    // ════════════ An address per firm: the base address ════════════
    const H = details.hosts;
    const FIRM = hostOrigin(f.subdomain);
    const firmHost = new URL(FIRM).hostname;
    {
      // 1. Signed out.
      const ctx = await watchedContext(browser, seen, 'h1');
      const page = await ctx.newPage();
      await page.goto(SIGN_IN_ORIGIN + '/');
      const r = await staysOnLanding(page, SIGN_IN_ORIGIN);
      H.signedOut = r;
      if (!r.ok) problems.push(`base address (1): signed out, / ended on ${r.at}`);
      await ctx.close();
    }
    {
      const ctx = await watchedContext(browser, seen, 'h-sign-in');
      const page = await ctx.newPage();
      await signIn(page, f.email, f.password, SIGN_IN_ORIGIN);
      const signedInFirm = await inApp(page, FIRM, '/billing');
      H.signInLandsOn = page.url();
      if (!signedInFirm) throw new Error(`Signing in on the base address ended on ${page.url()}`);

      // 2. Signed in: `/` on the base address goes to the firm's start page.
      ctx.step = 'h2';
      const p2 = await ctx.newPage();
      await p2.goto(SIGN_IN_ORIGIN + '/');
      const went = await inApp(p2, FIRM, '/billing');
      H.signedIn = { endedOn: p2.url(), landingShown: landingIn(seen, 'h2'), splashShown: splashIn(seen, 'h2') };
      if (!went) problems.push(`base address (2): signed in, / ended on ${p2.url()}, not ${FIRM}/billing`);
      if (H.signedIn.landingShown.length) problems.push(`base address (2): the landing page showed on the way (${H.signedIn.landingShown.join(', ')})`);
      await shot(p2, 'c34-h2-base-into-firm');

      // 2b. Hand-over mode: the firm's own address without its session (as after a day away): `/` on the
      // base address still ends signed in on the firm, through the hand-over, with no sign-in form.
      if (BASE_DOMAIN === 'localhost') {
        ctx.step = 'h2b';
        await ctx.clearCookies({ domain: firmHost });
        const p2b = await ctx.newPage();
        await p2b.goto(SIGN_IN_ORIGIN + '/');
        const wentB = await inApp(p2b, FIRM, '/billing');
        const formShown = await p2b.locator('input[type="password"]').count();
        H.signedInFirmWithoutSession = { endedOn: p2b.url(), landingShown: landingIn(seen, 'h2b') };
        if (!wentB) problems.push(`base address (2b): the firm without its session, / ended on ${p2b.url()}`);
        if (formShown) problems.push('base address (2b): a sign-in form showed');
        if (H.signedInFirmWithoutSession.landingShown.length) problems.push('base address (2b): the landing page showed on the way');
        await p2b.close();
      }

      // 5. Signed in: the policy pages stay on the base address.
      ctx.step = 'h5';
      H.policyPages = {};
      for (const p of POLICY_PATHS) {
        await p2.goto(SIGN_IN_ORIGIN + p);
        const heading = await p2.locator('.lg-root h1').waitFor({ timeout: 15000 }).then(() => true, () => false);
        await sleep(p === '/pricing' ? STAY_MS : 500);
        const u = new URL(p2.url());
        const ok = heading && u.origin === SIGN_IN_ORIGIN && u.pathname === p;
        H.policyPages[p] = ok ? 'shown' : `ended on ${p2.url()}`;
        if (!ok) problems.push(`base address (5): signed in, ${p} ended on ${p2.url()}`);
      }

      // 3. Logout on the firm: the landing page on the base address, and it stays. Back: the sign-in.
      ctx.step = 'h3';
      await p2.goto(FIRM + '/billing');
      await inApp(p2, FIRM, '/billing');
      await p2.locator('.sidebar-foot').getByRole('button', { name: 'Logout' }).click();
      await p2.waitForURL((u) => u.origin === SIGN_IN_ORIGIN && u.pathname === '/', { timeout: 20000 });
      const stay = await staysOnLanding(p2, SIGN_IN_ORIGIN);
      await p2.reload();
      const afterReload = await staysOnLanding(p2, SIGN_IN_ORIGIN);
      const markAfter = await hintOf(p2);
      await shot(p2, 'c34-h3-after-logout');
      await p2.goBack();
      const back = await p2.locator('input[type="email"]').waitFor({ timeout: 20000 }).then(() => true, () => false);
      await sleep(1000);
      const backAt = new URL(p2.url());
      H.logout = { endedOn: stay.at, stayed: stay.ok, afterReload: afterReload.ok, markAfter, back: p2.url() };
      if (!stay.ok) problems.push(`base address (3): after logout ended on ${stay.at} (or didn't stay)`);
      if (!afterReload.ok) problems.push(`base address (3): reloading / after logout ended on ${afterReload.at}`);
      if (markAfter !== null) problems.push('base address (3): the signed-in mark stayed after logout');
      if (!back || backAt.origin !== SIGN_IN_ORIGIN || backAt.pathname !== '/login') problems.push(`base address (3): Back after logout ended on ${p2.url()}`);
      await ctx.close();
    }
    for (const kind of ['cleared', 'expired']) {
      // 4. On the base address.
      const ctx = await watchedContext(browser, seen, `h4-${kind}`);
      const page = await ctx.newPage();
      await signIn(page, f.email, f.password, SIGN_IN_ORIGIN);
      await inApp(page, FIRM, '/billing');
      // The mark is the base address's own (localStorage is per address): read there, on a page that stays.
      const probe = await ctx.newPage();
      await probe.goto(SIGN_IN_ORIGIN + '/pricing');
      await probe.locator('.lg-root h1').waitFor({ timeout: 15000 });
      const markBefore = await hintOf(probe);
      await probe.close();
      let token = null;
      if (kind === 'cleared') await ctx.clearCookies();
      else token = await expireSession(ctx, SIGN_IN_ORIGIN);
      await page.goto(SIGN_IN_ORIGIN + '/');
      const r = await staysOnLanding(page, SIGN_IN_ORIGIN);
      const markAfter = await hintOf(page);
      const login = await logInShowsForm(page, SIGN_IN_ORIGIN);
      H[`session${kind[0].toUpperCase()}${kind.slice(1)}`] = { markBefore: !!markBefore, token, landing: r, markAfter, logIn: login };
      if (!markBefore) problems.push(`base address (4, ${kind}): no signed-in mark on the base address after signing in`);
      if (!r.ok) problems.push(`base address (4, ${kind}): / ended on ${r.at}, not the landing page`);
      if (markAfter !== null) problems.push(`base address (4, ${kind}): the mark stayed after the check said signed out`);
      if (!login.ok) problems.push(`base address (4, ${kind}): Log in ended on ${login.at} without the sign-in form`);
      await ctx.close();
    }
    {
      // 2, the platform admin: `/` on the base address opens the console on its own address.
      const ADMIN = hostOrigin('admin');
      const ctx = await watchedContext(browser, seen, 'h2-admin');
      const page = await ctx.newPage();
      await signIn(page, SECRETS.adminEmail, SECRETS.adminPassword, SIGN_IN_ORIGIN);
      await inConsole(page, ADMIN);
      ctx.step = 'h2-admin-root';
      const p = await ctx.newPage();
      await p.goto(SIGN_IN_ORIGIN + '/');
      const ok = await inConsole(p, ADMIN);
      H.admin = { endedOn: p.url(), landingShown: landingIn(seen, 'h2-admin-root') };
      if (!ok) problems.push(`base address (2, admin): / ended on ${p.url()}, not ${ADMIN}/admin`);
      if (H.admin.landingShown.length) problems.push('base address (2, admin): the landing page showed on the way');
      await ctx.close();
    }

    const correct = problems.length === 0;
    verdict(ID, correct,
      correct
        ? `One host and ${details.hosts.mode}: signed out, / is the landing page; signed in, / goes into the app (the owner's first page, the admin console) without the landing page showing; logout lands on the landing page and stays, Back goes to the sign-in; a cleared or expired session gets the landing page and Log in the form; the policy pages stay while signed in.`
        : problems.join('; '),
      details);
  } finally {
    await browser.close();
  }
});
