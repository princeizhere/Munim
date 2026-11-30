// C46 (22 Nov 2026): a supplier's companies (owner: names only, no product counts; one row per supplier).
// Correct behaviour asserted:
//   1. Suppliers page, computer: Sharma (bought ITC Rs 2,000 and Nestlé Rs 1,000) is one row whose Companies
//      cell reads "ITC · Nestlé", with no counts; Gupta (bought Parle) reads "Parle".
//   2. The Company filter lists the companies; ticking Nestlé leaves only Sharma; Show all brings both back.
//   3. The search finds a supplier by a company bought from them ("parle" → Gupta).
//   4. A 390 px phone: the Company filter is there, and the page doesn't scroll sideways.
import { createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, verdict, WEB } from './lib.mjs';

const ID = 'C46';

await run(ID, async () => {
  const f = await createFirm('c46');
  const r = rand();
  const maggi = await createProduct(f.owner, `Maggi ${r}`, 14, 0, { company: 'Nestlé', mrp: 15 });
  const classic = await createProduct(f.owner, `Classic ${r}`, 20, 0, { company: 'ITC', mrp: 25 });
  const parle = await createProduct(f.owner, `Parle-G ${r}`, 10, 0, { company: 'Parle', mrp: 10 });
  const sharma = await f.owner.post('/suppliers', { name: `Sharma Traders ${r}` });
  const gupta = await f.owner.post('/suppliers', { name: `Gupta Agency ${r}` });
  const buy = (supplierId, lines) => f.owner.post('/purchases', {
    supplierId, paidAmount: 0,
    items: lines.map(([p, quantity, costPrice]) => ({ productId: p.id, quantity, costPrice, mrp: costPrice * 2 })),
  });
  await buy(sharma.id, [[maggi, 100, 10], [classic, 100, 20]]);
  await buy(gupta.id, [[parle, 50, 8]]);

  const problems = [];
  const browser = await launch();
  try {
    const desk = await newContext(browser);
    const page = await desk.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/suppliers`);
    const rowOf = (s) => page.getByRole('button', { name: `Bills from ${s.name}` });
    await rowOf(sharma).waitFor({ timeout: 20000 });
    await sleep(500);

    // 1: one row each, names only.
    const sharmaRows = await rowOf(sharma).count();
    const sharmaText = (await rowOf(sharma).innerText()).replace(/\s+/g, ' ');
    const guptaText = (await rowOf(gupta).innerText()).replace(/\s+/g, ' ');
    if (sharmaRows !== 1) problems.push(`1: Sharma shows ${sharmaRows} times`);
    if (!sharmaText.includes('ITC · Nestlé')) problems.push(`1: Sharma's row reads "${sharmaText}", not "ITC · Nestlé"`);
    if (/Nestlé\s*\d|ITC\s*\d/.test(sharmaText)) problems.push('1: Sharma\'s companies show counts');
    if (!guptaText.includes('Parle')) problems.push(`1: Gupta's row reads "${guptaText}", without Parle`);
    const heading = await page.getByText('Companies', { exact: true }).first().isVisible().catch(() => false);
    if (!heading) problems.push('1: no "Companies" column heading');
    await shot(page, 'c46-1-list');

    // 2: the Company filter.
    await page.getByTestId('supplier-company-filter').click();
    const filter = page.getByTestId('multi-filter');
    await filter.waitFor({ timeout: 10000 });
    await filter.locator('button[aria-pressed]', { hasText: 'Nestlé' }).waitFor({ timeout: 10000 });
    const choices = (await filter.innerText()).replace(/\s+/g, ' ');
    if (!choices.includes('ITC') || !choices.includes('Parle')) problems.push(`2: the filter's choices read "${choices}"`);
    await filter.locator('button[aria-pressed]', { hasText: 'Nestlé' }).click();
    await filter.getByTestId('multi-filter-apply').click();
    await sleep(1200);
    await shot(page, 'c46-2-filtered');
    if (!(await rowOf(sharma).isVisible()) || (await rowOf(gupta).count()) !== 0) {
      problems.push('2: filtering by Nestlé didn\'t leave Sharma alone');
    }
    // Nestlé unticked: the button reads "Show all".
    await page.getByTestId('supplier-company-filter').click();
    await filter.locator('button[aria-pressed]', { hasText: 'Nestlé' }).click();
    await filter.getByTestId('multi-filter-apply').click();
    await sleep(1200);
    if ((await rowOf(gupta).count()) !== 1 || (await rowOf(sharma).count()) !== 1) problems.push('2: Show all didn\'t bring both back');

    // 3: the search.
    await page.getByPlaceholder('Search by name, GSTIN, phone, or company...').fill('parle');
    await sleep(1500);
    if ((await rowOf(gupta).count()) !== 1 || (await rowOf(sharma).count()) !== 0) problems.push('3: searching "parle" didn\'t find Gupta alone');
    await desk.close();

    // 4: a phone.
    const phone = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const pp = await phone.newPage();
    await signIn(pp, f.email, f.password);
    await pp.goto(`${WEB}/suppliers`);
    await pp.getByTestId('supplier-company-filter').waitFor({ timeout: 20000 });
    await sleep(800);
    const wide = await pp.evaluate(() => document.documentElement.scrollWidth > window.innerWidth + 1);
    if (wide) problems.push('4: the phone page scrolls sideways');
    await shot(pp, 'c46-4-phone');
    await phone.close();
  } finally {
    await browser.close();
  }
  verdict(ID, problems.length === 0,
    problems.length === 0
      ? 'Sharma is one row reading "ITC · Nestlé" (no counts), Gupta "Parle"; the Company filter leaves Sharma alone for Nestlé and shows both again; "parle" finds Gupta; on a 390 px phone the filter is there with no sideways scroll.'
      : problems.join('; '));
});
