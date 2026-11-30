// A3 (Part A #3): captureContextFirm() calls history.replaceState during render, after the
// router has read the location. Signed out, opening <app>/staff?firm=<sub>: the address bar
// loses ?firm, but the router still has it, so the redirect to /login?next=… carries firm= again.
//
// Correct behaviour asserted: the sign-in redirect's `next` is the app address's /staff (no firm=
// in it), matching the address bar the page itself cleaned. There's one sign-in (on the app address
// from 28 Oct 2026, on the base address since 31 Oct): the firm a tab came from doesn't brand it (the
// generic title, no firm logo), and signing in there goes on to /staff on the app address.
// Also (31 Oct 2026): the app address's old /login moves to the base address's, keeping a `next`
// (a path there becomes the app address's page) and dropping one to another site; it never shows
// a sign-in form itself.
import {
  APP_ORIGIN, SIGN_IN_ORIGIN, createFirm, hostOrigin, launch, newContext, shot, verdict, run, sleep, watchSignInForms,
} from './lib.mjs';

const ID = 'A3';
const APP = APP_ORIGIN;

await run(ID, async () => {
  const f = await createFirm('a3');
  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const formsAt = await watchSignInForms(ctx);
    const page = await ctx.newPage();
    // Record every address the page sets (replaceState/pushState) in order.
    await page.addInitScript(() => {
      const log = [];
      window.__urlLog = log;
      for (const fn of ['replaceState', 'pushState']) {
        const orig = history[fn].bind(history);
        history[fn] = (state, title, url) => {
          log.push({ fn, url: url == null ? null : String(url), at: performance.now() });
          return orig(state, title, url);
        };
      }
    });
    const start = `${APP}/staff?firm=${f.subdomain}`;
    await page.goto(start);
    await page.waitForURL((u) => u.pathname === '/login', { timeout: 20000 });
    await page.locator('input[type="email"]').waitFor();
    await sleep(300);
    const finalUrl = new URL(page.url());
    const next = finalUrl.searchParams.get('next');
    const urlLog = await page.evaluate(() => window.__urlLog);
    const contextFirm = await page.evaluate(() => sessionStorage.getItem('munim:context-firm'));
    const title = (await page.locator('#lg-title').innerText()).trim();
    const firmLogo = await page.locator('.lg-card .avatar, .lg-card img').count();
    await shot(page, 'a3-firm-param-login-next');

    // Informational: sign in from here and see where the kept parameter ends up.
    await page.locator('input[type="email"]').fill(f.email);
    await page.locator('input[type="password"]').fill(f.password);
    await page.locator('button[type="submit"]').click();
    await page.waitForURL((u) => u.pathname !== '/login', { timeout: 20000 }).catch(() => {});
    await sleep(1500);
    const afterSignIn = page.url();
    const generic = finalUrl.origin === SIGN_IN_ORIGIN && title === 'Welcome back' && firmLogo === 0;
    const backOnStaff = afterSignIn === APP + '/staff';
    const urlLogAfter = await page.evaluate(() => window.__urlLog);

    // The app address's old /login (bookmarks, links from before 31 Oct 2026), in a fresh context.
    const moves = {};
    const oldLinks = {
      plain: [`${APP}/login`, null],
      pathNext: [`${APP}/login?next=%2Fstaff`, APP + '/staff'],
      firmNext: [`${APP}/login?next=${encodeURIComponent(hostOrigin(f.subdomain) + '/billing')}`, hostOrigin(f.subdomain) + '/billing'],
      otherSite: [`${APP}/login?next=${encodeURIComponent('https://evil.example/steal')}`, null],
      protocolRelative: [`${APP}/login?next=${encodeURIComponent('//evil.example/steal')}`, null],
    };
    const octx = await newContext(browser);
    const oldForms = await watchSignInForms(octx);
    const op = await octx.newPage();
    for (const [name, [link, wantNext]] of Object.entries(oldLinks)) {
      await op.goto(link);
      await op.waitForURL((u) => u.origin === SIGN_IN_ORIGIN && u.pathname === '/login', { timeout: 20000 });
      await op.locator('input[type="email"]').waitFor();
      const u = new URL(op.url());
      moves[name] = { link, landed: u.href, next: u.searchParams.get('next'), ok: u.searchParams.get('next') === wantNext };
    }
    const oldFormOrigins = [...new Set(oldForms.map((href) => new URL(href).origin))];
    await octx.close();
    const movesOk = Object.values(moves).every((m) => m.ok) && oldFormOrigins.every((o) => o === SIGN_IN_ORIGIN);
    const formOrigins = [...new Set(formsAt.map((href) => new URL(href).origin))];

    const details = {
      opened: start,
      addressBarWrites: urlLog,
      loginUrl: finalUrl.pathname + finalUrl.search,
      nextParam: next,
      sessionContextFirm: contextFirm,
      signInPage: { origin: finalUrl.origin, title, firmLogo },
      afterSignIn,
      addressBarWritesAfterSignIn: urlLogAfter,
      signInFormOn: formOrigins,
      oldAppLogin: moves,
      oldAppLoginFormOn: oldFormOrigins,
    };
    const cleanNext = next === APP + '/staff';
    const correct = cleanNext && generic && backOnStaff && movesOk && formOrigins.every((o) => o === SIGN_IN_ORIGIN);
    verdict(ID, correct,
      correct
        ? `Redirected to the generic sign-in on the base address, /login?next=${next}, without the firm parameter; signing in went on to ${afterSignIn}. The app address's old /login moved there, next kept or dropped as it should be.`
        : !cleanNext
          ? `Address bar was rewritten to ${urlLog.find((e) => e.fn === 'replaceState' && e.url && !e.url.includes('firm='))?.url ?? '(no cleanup seen)'} but the redirect went to ${finalUrl.pathname}${finalUrl.search} (next=${next}).`
          : !movesOk
            ? `The app address's old /login: ${JSON.stringify(moves)}; forms on ${oldFormOrigins.join(', ')}.`
            : `Sign-in page on ${finalUrl.origin} titled "${title}" with ${firmLogo} logo(s); after signing in: ${afterSignIn}; forms on ${formOrigins.join(', ')}.`,
      details);
  } finally {
    await browser.close();
  }
});
