// CR-A6-5 (Codex review, 4 Nov 2026): when the browser's storage is blocked or full, the retry id
// (client/src/lib/saveRequestId.ts) was kept nowhere, so retrying the same save made a new id and
// the server recorded the money or stock again. Pure logic: the module is loaded through the Vite
// dev server into a page whose storage throws, and called directly.
//
// Correct behaviour asserted: the same body gets the same id twice; a changed body, or a cleared
// id, gets a new one.
import { WEB, launch, newContext, verdict, run } from './lib.mjs';

const ID = 'CR-A6-5';

await run(ID, async () => {
  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await page.goto(WEB + '/');
    const r = await page.evaluate(async () => {
      const { saveRequestId, clearSaveRequestId } = await import('/src/lib/saveRequestId.ts');
      const full = () => { throw new DOMException('quota', 'QuotaExceededError'); };
      Storage.prototype.setItem = full;
      const body = { amount: 4000, paymentMode: 'CASH' };
      const out = {};
      for (const [name, perTab] of [['shared', false], ['tab', true]]) {
        const args = perTab ? [true] : [];
        const a = saveRequestId(1, 'cr-a6-5', body, ...args);
        const b = saveRequestId(1, 'cr-a6-5', { ...body }, ...args);
        const c = saveRequestId(1, 'cr-a6-5', { ...body, amount: 5000 }, ...args);
        clearSaveRequestId(1, 'cr-a6-5', ...args);
        const d = saveRequestId(1, 'cr-a6-5', { ...body, amount: 5000 }, ...args);
        out[name] = { retrySame: a === b, changedNew: c !== b, clearedNew: d !== c };
      }
      return out;
    });
    const ok = Object.values(r).every((x) => x.retrySame && x.changedNew && x.clearedNew);
    verdict(ID, ok,
      ok ? 'With storage failing, a retry of the same save keeps its id; a change or a clear gets a new one.'
        : `With storage failing: ${JSON.stringify(r)}`,
      r);
  } finally {
    await browser.close();
  }
});
