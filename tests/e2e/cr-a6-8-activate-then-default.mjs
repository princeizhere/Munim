// CR-A6-8 (Codex review, 4 Nov 2026): Settings > Warehouses, in one edit: switching an inactive
// godown on shows its Make default, and both can be drafted together. Save made it the default
// first, which the server refuses for an inactive godown, so the switch-on was never reached and
// every Save failed the same way.
//
// Correct behaviour asserted: Save switches the godown on and makes it the default.
import {
  WEB, createFirm, launch, newContext, signIn, shot, verdict, run, sleep,
} from './lib.mjs';

const ID = 'CR-A6-8';

await run(ID, async () => {
  const f = await createFirm('cra68');
  const g = await f.owner.post('/warehouses', { name: 'Godown CR68' });
  await f.owner.patch(`/warehouses/${g.id}/active`, { active: false });

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/settings`);
    // Godowns is a Settings tile, opened in the side panel (6 Nov 2026).
    await page.getByTestId('settings-item-godowns').click({ timeout: 20000 });
    // The row buttons work at once, no Edit first (19 Nov 2026).
    const row = page.locator('div.px-4.py-3', { hasText: 'Godown CR68' });
    await row.waitFor({ timeout: 20000 });
    await row.getByRole('button', { name: 'Activate' }).click();
    await row.getByRole('button', { name: 'Make default' }).click();
    await page.getByRole('button', { name: 'Save Warehouses' }).click();
    await sleep(2500);
    await shot(page, 'cr-a6-8-activate-then-default');
    const after = (await f.owner.get('/warehouses')).find((w) => w.id === g.id);
    const ok = after?.active === true && after?.isDefault === true;
    verdict(ID, ok,
      ok ? 'Save switched the godown on and made it the default.'
        : `After Save: active ${after?.active}, default ${after?.isDefault}`,
      { after });
  } finally {
    await browser.close();
  }
});
