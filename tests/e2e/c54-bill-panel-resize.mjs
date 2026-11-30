// C54 (26 Nov 2026): on Billing, the line between the products and the Active Bill can be dragged left or
// right to make the bill wider or narrower, only while the sidebar is folded (owner).
// Correct behaviour asserted, on a 1440 px computer screen:
//   1. Sidebar open: the bill is 380 px and there's no divider to drag.
//   2. Sidebar folded: the divider is there; dragging it 200 px left makes the bill 580 px (products narrower,
//      their cards re-flow to fewer per row); dragging it far right stops at 320 px; far left stops where the
//      products keep 420 px.
//   3. The arrow keys move it (Left: wider by 16 px); a double-click puts it back to 380 px.
//   4. The width is kept: after a reload (sidebar folded again) the bill is as it was left.
//   5. Opening the sidebar puts the bill back to 380 px and hides the divider; folding it again brings back
//      the dragged width.
import { createFirm, createProduct, launch, newContext, run, shot, signIn, sleep, verdict, WEB } from './lib.mjs';

const ID = 'C54';

await run(ID, async () => {
  const f = await createFirm('c54');
  for (const n of ['Atta', 'Bread', 'Chai', 'Dal', 'Eggs', 'Flour', 'Ghee', 'Honey']) await createProduct(f.owner, `${n} ${f.shopId}`, 50, 20, { mrp: 60 });
  const problems = [];
  const details = {};
  const browser = await launch();
  try {
    const ctx = await newContext(browser, { viewport: { width: 1440, height: 900 } });
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/billing`);
    const panel = page.getByTestId('billing-bill-panel');
    const grid = page.getByTestId('billing-product-grid');
    const handle = page.getByTestId('bill-resize');
    await grid.waitFor({ timeout: 20000 });
    const width = async () => Math.round((await panel.boundingBox()).width);
    const columns = () => grid.evaluate((g) => getComputedStyle(g).gridTemplateColumns.split(' ').length);
    const toggle = async () => {
      await page.getByRole('button', { name: /^(Collapse|Expand) sidebar$/ }).click();
      await sleep(400);
    };
    const drag = async (dx) => {
      const b = await handle.boundingBox();
      const x = b.x + b.width / 2, y = b.y + b.height / 2;
      await page.mouse.move(x, y);
      await page.mouse.down();
      await page.mouse.move(x + dx / 2, y, { steps: 5 });
      await page.mouse.move(x + dx, y, { steps: 5 });
      await page.mouse.up();
      await sleep(200);
    };

    // 1. Sidebar open.
    details.open = { width: await width(), handles: await handle.count() };
    if (details.open.width !== 380 || details.open.handles !== 0) problems.push(`1: sidebar open: ${JSON.stringify(details.open)}`);

    // 2. Folded, then dragged.
    await toggle();
    details.folded = { width: await width(), handle: await handle.isVisible(), columns: await columns() };
    if (details.folded.width !== 380 || !details.folded.handle) problems.push(`2: folded: ${JSON.stringify(details.folded)}`);
    await drag(-200);
    details.wider = { width: await width(), columns: await columns() };
    if (Math.abs(details.wider.width - 580) > 2) problems.push(`2: dragged 200 px left: ${details.wider.width} px, not 580`);
    if (!(details.wider.columns < details.folded.columns)) problems.push(`2: cards didn't re-flow (${details.folded.columns} → ${details.wider.columns} per row)`);
    await shot(page, 'c54-wider');
    await drag(800);
    details.narrowest = await width();
    if (details.narrowest !== 320) problems.push(`2: dragged far right: ${details.narrowest} px, not 320`);
    await drag(-2000);
    const row = Math.round((await page.locator('[data-testid="billing-bill-panel"]').evaluate((p) => p.parentElement.getBoundingClientRect().width)));
    details.widest = { width: await width(), row };
    if (details.widest.width !== row - 420) problems.push(`2: dragged far left: ${details.widest.width} px, not ${row - 420} (products keep 420)`);

    // 3. Keys and double-click.
    await handle.dblclick();
    await sleep(200);
    const reset = await width();
    await handle.focus();
    await page.keyboard.press('ArrowLeft');
    await sleep(100);
    const key = await width();
    details.keys = { reset, afterLeft: key };
    if (reset !== 380 || key !== 396) problems.push(`3: double-click ${reset} (380), Left ${key} (396)`);

    // 4. Kept after a reload.
    await drag(-104); // 396 → 500
    const kept = await width();
    await page.reload();
    await grid.waitFor({ timeout: 20000 });
    // The sidebar opens unfolded after a reload: fold it again.
    if (await page.getByRole('button', { name: 'Expand sidebar' }).count() === 0) await toggle();
    const afterReload = await width();
    details.reload = { kept, afterReload };
    if (Math.abs(kept - 500) > 2 || afterReload !== kept) problems.push(`4: kept ${kept} (500), after reload ${afterReload}`);

    // 5. Sidebar open again, then folded.
    await toggle();
    const reopened = { width: await width(), handles: await handle.count() };
    await toggle();
    const refolded = await width();
    details.toggled = { reopened, refolded };
    if (reopened.width !== 380 || reopened.handles !== 0 || refolded !== kept) problems.push(`5: ${JSON.stringify(details.toggled)}`);
    await shot(page, 'c54-refolded');
    await ctx.close();
  } finally {
    await browser.close();
  }
  verdict(ID, problems.length === 0,
    problems.length === 0
      ? 'Sidebar open: bill 380 px, no divider. Folded: dragging the divider 200 px left makes the bill 580 px and the cards re-flow; it stops at 320 px and where the products keep 420 px; Left arrow +16 px, double-click back to 380; the width is kept after a reload and comes back when the sidebar is folded again.'
      : problems.join('; '), details);
});
