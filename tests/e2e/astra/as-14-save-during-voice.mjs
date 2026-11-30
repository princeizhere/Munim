// AS-14: Save Bill stays enabled while a voice utterance is still provisional. The interim
// match puts Maggi x1 in the cart; saving then bills 1 unit, and the final result (qty 5)
// that lands afterwards refills the just-cleared cart (BillingPage.tsx:669 saveBlocked has no
// voice term; resetBill doesn't cancel the queued final result).
//
// Scenario: "paanch maggi" interim -> click Save Bill (the Active Bill panel stays usable
// while the voice panel is open) -> the final result arrives 1 s later.
//
// Correct behaviour asserted: either Save is blocked until the utterance settles, or the
// saved bill has 5 Maggi; and after the save the cart stays empty (no ghost line).
import { createFirm, createProduct, launch, shot, verdict, run, sleep, until, sql, openPayment } from '../lib.mjs';
import { openBilling, startVoice, parse, interimItem, cartLines } from './common.mjs';

const ID = 'AS-14';

await run(ID, async () => {
  const f = await createFirm('as14');
  const maggi = await createProduct(f.owner, 'Maggi 70g', 14, 200);
  const final = await parse(f.owner, 'paanch maggi');

  const browser = await launch({ voice: true });
  try {
    const { page, voice } = await openBilling(browser, f, { waitFor: /Maggi 70g/ });
    const sock = await startVoice(page, voice);
    const bills = [];
    page.on('request', (r) => {
      if (r.method() === 'POST' && /\/api\/v1\/bills$/.test(new URL(r.url()).pathname)) bills.push(r.postDataJSON());
    });

    voice.send(sock, { type: 'interim_result', text: 'paanch maggi', products: [interimItem(maggi, 'paanch maggi')] });
    const qty = page.getByLabel('Quantity for Maggi 70g');
    await until(async () => (await qty.count()) > 0, 5000, 'interim line');
    const cartAtSave = await cartLines(page);

    // Save Bill is in the Payment sheet since 11 Nov 2026: open it (if Payment is on) and look there.
    const save = page.getByRole('button', { name: /Save Bill/ });
    const paymentOn = await page.getByTestId('billing-payment').isEnabled();
    if (paymentOn) await openPayment(page);
    const saveEnabledWhileProvisional = paymentOn && await save.isEnabled();
    let saveResponse = null;
    if (saveEnabledWhileProvisional) {
      const [resp] = await Promise.all([
        page.waitForResponse((r) => r.request().method() === 'POST' && /\/api\/v1\/bills$/.test(new URL(r.url()).pathname)),
        save.click(),
      ]);
      saveResponse = await resp.json();
      await until(async () => (await cartLines(page)).length === 0, 5000, 'cart cleared after save');
    }
    const cartAfterSave = await cartLines(page);

    await sleep(1000);
    voice.send(sock, { type: 'result', text: 'paanch maggi', products: final });
    await sleep(1000);
    const cartAfterFinal = await cartLines(page);
    await shot(page, 'as-14-save-during-voice');

    const savedQty = saveResponse ? saveResponse.items?.[0]?.quantity : null;
    const dbQty = saveResponse ? sql(`select quantity from bill_items where bill_id=${saveResponse.id}`) : null;
    const savedOk = !saveEnabledWhileProvisional || Number(savedQty) === 5;
    const noGhost = !saveEnabledWhileProvisional || cartAfterFinal.length === 0;
    const correct = savedOk && noGhost;
    verdict(ID, correct,
      correct
        ? (saveEnabledWhileProvisional ? 'Saved bill had 5 Maggi and the cart stayed empty.' : 'Save was blocked while the utterance was provisional.')
        : `Save Bill was enabled with the provisional line (${cartAtSave.map((l) => `${l.name} x${l.qty}`).join(', ')}); the saved bill ${saveResponse?.billNumber} has Maggi x${savedQty} (DB: ${dbQty}) for "paanch maggi", and the late final result then put ${cartAfterFinal.map((l) => `${l.name} x${l.qty}`).join(', ') || 'nothing'} back into the cleared cart. Expected: Save blocked (or 5 billed) and an empty cart.`,
      {
        serverFinalParse: final, cartAtSave, saveEnabledWhileProvisional, postedBill: bills[0] ?? null,
        savedBill: saveResponse && { id: saveResponse.id, billNumber: saveResponse.billNumber, total: saveResponse.totalAmount, items: saveResponse.items?.map((i) => ({ name: i.productName, quantity: i.quantity })) },
        dbQty, cartAfterSave, cartAfterFinal,
      });
  } finally {
    await browser.close();
  }
});
