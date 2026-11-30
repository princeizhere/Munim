// CR-A6-2 (Codex review, 4 Nov 2026): a purchase invoice read on the import turned into the Update
// Inventory review (invoiceOf, client/src/services/importApi.ts) with
//  - the server's cost thrown away: 10 at Rs 100 less a flat Rs 200 off the line (no amount column)
//    is cost 80 on the server (values.cost_price), but the review got 100 from the rate;
//  - an unread quantity (UNREAD, no qty) taken as 1, so a named Rs 100 line was ready to buy.
// Pure logic: the module is loaded through the Vite dev server into a page and called directly.
//
// Correct behaviour asserted: cost 80; the unread line's quantity is 0 (the review asks for it).
import { WEB, launch, newContext, verdict, run } from './lib.mjs';

const ID = 'CR-A6-2';

await run(ID, async () => {
  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    await page.goto(WEB + '/');
    const lines = await page.evaluate(async () => {
      const { invoiceOf } = await import('/src/services/importApi.ts');
      const row = (n, status, values) => ({ row: n, page: 0, status, values, raw: [], notes: [], match: null });
      const preview = {
        fileName: 'invoice.csv', target: 'PURCHASE_LINES', header: null,
        counts: { ok: 1, check: 0, unread: 1 },
        rows: [
          row(1, 'OK', { name: 'Elbow 110mm', qty: '10', rate: 100, cost_price: 80 }),
          row(2, 'UNREAD', { name: 'Tee 75mm', rate: 100 }),
        ],
      };
      return invoiceOf(preview).lines;
    });
    const [flat, unread] = lines;
    const costOk = flat?.costPrice === 80;
    const unreadOk = unread?.quantity === 0;
    verdict(ID, costOk && unreadOk,
      costOk && unreadOk ? 'The server\'s cost (80) is kept, and the unread line has no quantity (0) to correct.'
        : [
          !costOk && `flat-discount line cost ${flat?.costPrice} (server worked out 80)`,
          !unreadOk && `unread line got quantity ${unread?.quantity} (should stay 0, unresolved)`,
        ].filter(Boolean).join('; '),
      { lines });
  } finally {
    await browser.close();
  }
});
