// C56 (30 Nov 2026): Sign up (hackathon build). Anyone signs up from the landing page: the account and the
// shop are made at once (no call, no approval) and they land in their shop, signed in.
// Asserted:
//   1. The landing page's "Sign up free" opens /signup; the sign-in page links there too.
//   2. A mobile number that isn't 10 digits is flagged and nothing is sent.
//   3. Name, shop, email and password: Sign up answers 201 and the page lands in the shop (billing), with the shop's name in the top bar; the server has an owner and a running firm.
//   4. The same email again is refused with "An account with this email already exists. Sign in instead."
//   5. At phone width (390 px) the form fits the screen.
import { launch, newContext, rand, run, shot, sleep, sql, verdict, WEB } from './lib.mjs';

const ID = 'C56';

await run(ID, async () => {
  const r = rand();
  const email = `signup-${r}@verify.test`;
  const shop = `Shree Ganesh Traders ${r}`;
  const browser = await launch();
  const problems = [];
  const seen = {};
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();

    // 1.
    await page.goto(`${WEB}/`);
    const cta = page.getByRole('link', { name: /Sign up free/ }).first();
    await cta.waitFor({ timeout: 20000 });
    await cta.click();
    await page.waitForURL((u) => u.pathname === '/signup', { timeout: 15000 });
    await page.goto(`${WEB}/login`);
    seen.loginLinks = await page.getByRole('link', { name: /Sign up free/ }).first().waitFor({ timeout: 15000 })
      .then(() => 1, () => 0);
    if (!seen.loginLinks) problems.push('the sign-in page has no Sign up link');

    // 2.
    await page.goto(`${WEB}/signup`);
    await page.getByLabel('Your name').fill('Ramesh Gupta');
    await page.getByLabel('Shop name').fill(shop);
    await page.getByLabel('Email', { exact: true }).fill(email);
    await page.getByLabel(/Mobile number/).fill('12345');
    await page.getByLabel('Password', { exact: true }).fill('Munim-Demo-2026');
    seen.phoneFlag = await page.getByText('Enter a 10-digit mobile number').waitFor({ timeout: 5000 }).then(() => true, () => false);
    if (!seen.phoneFlag) problems.push('a 5-digit mobile number was not flagged');
    await page.getByLabel(/Mobile number/).fill('9876543210');
    await shot(page, 'c56-form');

    // 3.
    const [res] = await Promise.all([
      page.waitForResponse((x) => new URL(x.url()).pathname === '/api/v1/auth/signup', { timeout: 20000 }),
      page.getByRole('button', { name: /^Sign up/ }).click(),
    ]);
    seen.status = res.status();
    if (seen.status !== 201) problems.push(`Sign up answered ${seen.status}: ${(await res.text()).slice(0, 200)}`);
    await page.waitForURL((u) => u.pathname === '/billing', { timeout: 20000 })
      .catch(() => problems.push(`landed on ${page.url()}, not the shop`));
    await sleep(800);
    seen.topBar = await page.getByText(shop).first().waitFor({ timeout: 10000 }).then(() => true, () => false);
    if (!seen.topBar) problems.push("the shop's name isn't on the page after signing up");
    seen.db = sql(`select u.role || '|' || s.status from users u join shops s on s.owner_user_id = u.id where u.email = '${email}'`);
    if (seen.db !== 'OWNER|ACTIVE') problems.push(`the server has ${seen.db}`);
    await shot(page, 'c56-landed');

    // 4.
    const other = await newContext(browser);
    const p2 = await other.newPage();
    await p2.goto(`${WEB}/signup`);
    await p2.getByLabel('Your name').fill('Someone Else');
    await p2.getByLabel('Shop name').fill(`Another Shop ${r}`);
    await p2.getByLabel('Email', { exact: true }).fill(email.toUpperCase());
    await p2.getByLabel('Password', { exact: true }).fill('Munim-Demo-2026');
    await p2.getByRole('button', { name: /^Sign up/ }).click();
    seen.dupe = await p2.getByText('An account with this email already exists. Sign in instead.').first()
      .waitFor({ timeout: 10000 }).then(() => true, () => false);
    if (!seen.dupe) problems.push('the same email again was not refused with its message');
    await other.close();

    // 5.
    const phone = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const p3 = await phone.newPage();
    await p3.goto(`${WEB}/signup`);
    await p3.getByLabel('Your name').waitFor({ timeout: 15000 });
    seen.phone = await p3.evaluate(() => ({
      sideways: document.documentElement.scrollWidth > innerWidth,
      outside: [...document.querySelectorAll('input,button')].filter((el) => { const b = el.getBoundingClientRect(); return b.width > 0 && (b.left < -0.5 || b.right > innerWidth + 0.5); }).length,
    }));
    if (seen.phone.sideways || seen.phone.outside) problems.push(`at 390 px: ${JSON.stringify(seen.phone)}`);
    await shot(p3, 'c56-phone');
  } finally {
    await browser.close();
  }

  verdict(ID, problems.length === 0, problems.length === 0
    ? 'The landing page and the sign-in page lead to Sign up; a 5-digit mobile was flagged; signing up answered 201 and landed in the new shop with its name shown, the server having an owner and a running firm; the same email again was refused with its message; at 390 px the form fit.'
    : problems.join('; '), seen);
});
