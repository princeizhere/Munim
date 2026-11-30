// A4 (found 26 Oct 2026): with firm addresses on, signing in sent the owner to the firm's `/`.
// The owner isn't signed in on the firm's address yet, and there `/` shows the online catalogue
// to anyone not signed in (for customers), so the owner landed on their own catalogue instead
// of being signed in through the hand-over.
//
// Correct behaviour asserted, with the firm's catalogue on: signing in on the base address's /login
// (the only sign-in page: on the app address from 28 Oct 2026, on the base address since 31 Oct)
// ends on the firm's address, signed in (the app's sidebar, not the catalogue), on a staff page. The
// sign-in form only ever shows on the base address.
import {
  SIGN_IN_ORIGIN, BASE_DOMAIN, createFirm, launch, newContext, shot, signIn, verdict, run, sleep, watchSignInForms,
} from './lib.mjs';

const ID = 'A4';

await run(ID, async () => {
  const f = await createFirm('a4');
  await f.owner.put('/catalogue/settings', { enabled: true });
  const firmHost = `${f.subdomain}.${BASE_DOMAIN}`;

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const formsAt = await watchSignInForms(ctx);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password, SIGN_IN_ORIGIN);
    await page.waitForURL((u) => u.hostname === firmHost && u.pathname !== '/auth/handoff', { timeout: 30000 });
    await page.locator('nav a, h1').first().waitFor({ timeout: 20000 });
    await sleep(1500);
    const url = new URL(page.url());
    const sidebarLinks = await page.locator('nav a').count();
    const title = await page.title();
    await shot(page, 'a4-sign-in-lands-in-firm');

    const forms = [...new Set(formsAt.map((href) => new URL(href).origin))];
    const details = { finalUrl: url.href, sidebarLinks, title, signInFormOn: forms };
    const formOnlyOnBase = forms.length > 0 && forms.every((o) => o === SIGN_IN_ORIGIN);
    const correct = url.hostname === firmHost && url.pathname !== '/' && sidebarLinks > 0 && !/Order online/.test(title)
      && formOnlyOnBase;
    verdict(ID, correct,
      correct
        ? `Signed in on ${SIGN_IN_ORIGIN}/login and landed on ${url.host}${url.pathname} with the app's sidebar, not the catalogue.`
        : `Ended on ${url.href} (${sidebarLinks} sidebar links, title "${title}"), sign-in form shown on ${forms.join(', ') || 'no page'}.`,
      details);
  } finally {
    await browser.close();
  }
});
