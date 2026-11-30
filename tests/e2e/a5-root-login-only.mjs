// A5 (28 Oct 2026): one sign-in page, on the app's address; since 31 Oct 2026 on the base address
// (`<base>/login`). A firm's address has no sign-in page of its own, not even one that only redirects.
//
// Correct behaviour asserted, in whichever mode the servers run (the hand-over on *.localhost, or a
// shared cookie with E2E_BASE_DOMAIN=lvh.me E2E_COOKIE_DOMAIN=lvh.me):
//   (a) <firm>/login, typed by hand, goes straight to the sign-in with next = the firm's start
//       page. That page is the generic Munim sign-in (no firm logo, no firm name as its title), with a
//       quiet line naming the firm. Signing in lands on the firm's start page, signed in.
//   (b) a protected firm page while signed out (<firm>/billing) goes directly to the sign-in with
//       next = that page's full address: no <firm>/login on the way. Signing in lands on <firm>/billing.
//   (c) a bad `next` is ignored (another site, `//host`, a firm the person isn't in): signing in lands
//       on the person's own firm.
//   (d) logging out on the firm ends on the sign-in, and the firm is signed out after: a firm page goes to
//       the sign-in again, in a new tab and in the same tab straight away (Back after logging out).
//   (e) a password link opened on a firm's address opens on the base address, its token kept.
//   Throughout: no page on a firm's address ever shows a sign-in form.
import {
  SIGN_IN_ORIGIN, BASE_DOMAIN, createFirm, hostOrigin, launch, newContext, shot, sleep, until, verdict, run,
} from './lib.mjs';

const ID = 'A5';

/** Every address a context's pages show (page loads and in-app moves), and every sign-in form they render. */
async function watchedContext(browser, seen, label) {
  const ctx = await newContext(browser);
  const add = (kind, href) => { seen.push({ i: seen.length, label: ctx.label ?? label, kind, href }); };
  await ctx.exposeFunction('__a5seen', add);
  ctx.on('page', (page) => page.on('framenavigated', (frame) => {
    if (frame === page.mainFrame()) add('nav', frame.url());
  }));
  await ctx.addInitScript(() => {
    const report = (kind) => {
      try { window.__a5seen(kind, location.href); } catch { /* binding not there yet */ }
    };
    report('load');
    document.addEventListener('DOMContentLoaded', () => report('ready'));
    for (const fn of ['pushState', 'replaceState']) {
      const orig = history[fn].bind(history);
      history[fn] = (...args) => {
        // Only a move to another address (the router also rewrites the same one as it starts).
        const before = location.href;
        const out = orig(...args);
        if (location.href !== before) report('history');
        return out;
      };
    }
    let formSeen = false;
    new MutationObserver(() => {
      if (!formSeen && document.querySelector('input[type="password"]')) {
        formSeen = true;
        report('sign-in-form');
      }
    }).observe(document, { childList: true, subtree: true });
  });
  // Nothing ever leaves for another site.
  await ctx.route((url) => !url.hostname.endsWith(BASE_DOMAIN) && url.hostname !== '127.0.0.1', (r) => r.abort());
  return ctx;
}

/** Fills the sign-in form on this page and sends it; over the server's 30 a minute (a full run), waits and sends again. */
async function submitSignIn(page, email, password) {
  for (let waited = 0; ; waited += 5000) {
    await page.locator('input[type="email"]').fill(email);
    await page.locator('input[type="password"]').fill(password);
    const reply = page.waitForResponse((r) => r.url().includes('/api/v1/auth/login'), { timeout: 20000 });
    await page.locator('button[type="submit"]').click();
    const status = (await reply).status();
    if (status !== 429 || waited >= 75000) return status;
    await sleep(5000);
  }
}

const onSignIn = (u) => u.origin === SIGN_IN_ORIGIN && u.pathname === '/login';

/** Signed in on `host` at `path`: the app's own sidebar links (the loading skeleton has none), not a splash on the way. */
async function signedInOn(page, host, path) {
  await until(async () => {
    try {
      const u = new URL(page.url());
      return u.host === host && u.pathname === path && (await page.locator('aside.sidebar nav a').count()) > 0;
    } catch {
      return false; // between page loads
    }
  }, 30000, `signed in on ${host}${path}`);
}

await run(ID, async () => {
  const f = await createFirm('a5');
  const other = await createFirm('a5x'); // someone else's firm, for a `next` that isn't this owner's
  const FIRM = hostOrigin(f.subdomain);
  const firmHost = new URL(FIRM).host;
  const onFirm = (href) => { try { return new URL(href).host === firmHost; } catch { return false; } };
  const seen = [];
  const problems = [];
  const details = { mode: BASE_DOMAIN === 'localhost' ? 'hand-over (*.localhost)' : `shared cookie (${BASE_DOMAIN})`, firm: FIRM };

  const browser = await launch();
  try {
    // ── (a) <firm>/login typed by hand ──
    const ctxA = await watchedContext(browser, seen, 'a');
    const pa = await ctxA.newPage();
    await pa.goto(FIRM + '/login');
    await pa.waitForURL(onSignIn, { timeout: 20000 });
    await pa.locator('input[type="email"]').waitFor();
    // Up to here, the typed address itself is the only firm /login allowed.
    const typedUntil = seen.length;
    const nextA = new URL(pa.url()).searchParams.get('next');
    const quiet = await pa.getByText(`You'll go to ${f.shopName} after signing in.`).waitFor({ timeout: 10000 })
      .then(() => true, () => false);
    const title = (await pa.locator('#lg-title').innerText()).trim();
    const firmLogo = await pa.locator('.lg-card .avatar, .lg-card img').count();
    await shot(pa, 'a5-a-base-sign-in');
    const statusA = await submitSignIn(pa, f.email, f.password);
    const landedOk = await signedInOn(pa, firmHost, '/billing').then(() => true, () => false);
    const landedA = new URL(pa.url());
    details.a = { typed: FIRM + '/login', signInPage: { next: nextA, title, firmLogo, quietLine: quiet }, status: statusA, landed: landedA.href };
    if (nextA !== FIRM + '/') problems.push(`(a) next was ${nextA}, not ${FIRM}/`);
    if (title !== 'Welcome back' || firmLogo !== 0) problems.push(`(a) sign-in page titled "${title}" with ${firmLogo} logo(s)`);
    if (!quiet) problems.push(`(a) no "You'll go to ${f.shopName}" line`);
    if (!landedOk) problems.push(`(a) ended on ${landedA.href}, not signed in on the firm's start page`);

    // ── (b) a protected firm page while signed out ──
    const ctxB = await watchedContext(browser, seen, 'b');
    const pb = await ctxB.newPage();
    await pb.goto(FIRM + '/billing');
    await pb.waitForURL(onSignIn, { timeout: 20000 });
    await pb.locator('input[type="email"]').waitFor();
    const loginB = new URL(pb.url());
    const firmStopsB = seen.filter((e) => e.label === 'b' && onFirm(e.href)).map((e) => new URL(e.href).pathname);
    await submitSignIn(pb, f.email, f.password);
    const landedB = await signedInOn(pb, firmHost, '/billing').then(() => true, () => false);
    await shot(pb, 'a5-b-back-on-billing');
    details.b = { opened: FIRM + '/billing', signIn: loginB.href, firmPathsBeforeSignIn: [...new Set(firmStopsB)], landed: pb.url() };
    if (loginB.searchParams.get('next') !== FIRM + '/billing') problems.push(`(b) next was ${loginB.searchParams.get('next')}`);
    if (firmStopsB.some((p) => p !== '/billing')) problems.push(`(b) went through ${firmStopsB.join(', ')} on the firm's address`);
    if (!landedB) problems.push(`(b) ended on ${pb.url()}, not signed in on ${FIRM}/billing`);
    await ctxB.close();

    // ── (c) a bad `next` is ignored ──
    const bad = {
      otherSite: 'https://evil.example/steal',
      protocolRelative: '//evil.example/steal',
      notTheirFirm: hostOrigin(other.subdomain) + '/billing',
    };
    details.c = {};
    for (const [name, next] of Object.entries(bad)) {
      const ctx = await watchedContext(browser, seen, `c-${name}`);
      const pc = await ctx.newPage();
      await pc.goto(`${SIGN_IN_ORIGIN}/login?next=${encodeURIComponent(next)}`);
      await pc.locator('input[type="email"]').waitFor({ timeout: 20000 });
      await submitSignIn(pc, f.email, f.password);
      const ok = await signedInOn(pc, firmHost, '/billing').then(() => true, () => false);
      details.c[name] = { next, landed: pc.url() };
      if (!ok) problems.push(`(c) next=${next} ended on ${pc.url()}, not the owner's own firm`);
      await ctx.close();
    }

    // ── (d) logout on the firm ──
    ctxA.label = 'd';
    await pa.locator('.sidebar-foot').getByRole('button', { name: 'Logout' }).click();
    // Signed out, the landing page on the base address (Log in is on it).
    await pa.waitForURL((u) => u.origin === SIGN_IN_ORIGIN && u.pathname === '/', { timeout: 20000 });
    const afterLogout = new URL(pa.url());
    // The same tab at once, as with Back: the sign-in again, not "You're not signed in here".
    await pa.goto(FIRM + '/customers');
    const sameTabOk = await pa.waitForURL((u) => onSignIn(u) && u.searchParams.get('next') === FIRM + '/customers', { timeout: 20000 })
      .then(() => true, () => false);
    const sameTab = pa.url();
    const pd = await ctxA.newPage();
    await pd.goto(FIRM + '/billing');
    const signedOut = await pd.waitForURL(onSignIn, { timeout: 20000 }).then(() => true, () => false);
    await shot(pd, 'a5-d-after-logout');
    details.d = { afterLogout: afterLogout.href, firmAfterLogout: pd.url(), sameTabAtOnce: sameTab };
    if (!sameTabOk) problems.push(`(d) the same tab, just after logout, ended on ${sameTab}`);
    if (afterLogout.origin !== SIGN_IN_ORIGIN) problems.push(`(d) logout ended on ${afterLogout.href}`);
    if (!signedOut) problems.push(`(d) the firm still opened after logout: ${pd.url()}`);
    await ctxA.close();

    // ── (e) a password link on the firm's address ──
    const ctxE = await watchedContext(browser, seen, 'e');
    const pe = await ctxE.newPage();
    await pe.goto(FIRM + '/set-password?token=not-a-real-token');
    const linkOk = await pe.waitForURL((u) => u.origin === SIGN_IN_ORIGIN && u.pathname === '/set-password'
      && u.searchParams.get('token') === 'not-a-real-token', { timeout: 20000 }).then(() => true, () => false);
    details.e = { landed: pe.url() };
    if (!linkOk) problems.push(`(e) the password link ended on ${pe.url()}`);
    await ctxE.close();

    // ── Throughout ──
    const formsOnFirm = seen.filter((e) => e.kind === 'sign-in-form' && onFirm(e.href)).map((e) => `${e.label}: ${e.href}`);
    const firmLogins = seen.filter((e) => onFirm(e.href) && /^\/login/.test(new URL(e.href).pathname));
    // Only the address typed in (a) itself, as it loaded; never one the app moved to.
    const madeFirmLogins = firmLogins.filter((e) => !(e.i < typedUntil && e.label === 'a' && e.kind !== 'history'))
      .map((e) => `${e.label}/${e.kind}: ${e.href}`);
    details.signInFormsOnFirmAddress = formsOnFirm;
    details.firmLoginAddressesTheAppMade = madeFirmLogins;
    if (formsOnFirm.length) problems.push(`a sign-in form showed on the firm's address: ${formsOnFirm.join('; ')}`);
    if (madeFirmLogins.length) problems.push(`the app went to a firm /login: ${madeFirmLogins.join('; ')}`);

    const correct = problems.length === 0;
    verdict(ID, correct,
      correct
        ? `${details.mode}: ${f.subdomain}/login and /billing went straight to ${SIGN_IN_ORIGIN}/login (generic, "You'll go to ${f.shopName}") and back signed in; bad next values ignored; logout ended on the landing page; no sign-in form ever on the firm's address.`
        : problems.join('; '),
      details);
  } finally {
    await browser.close();
  }
});
