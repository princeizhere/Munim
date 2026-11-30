// B5-1 (CRITICAL): a voice-added catalog item is billed at Rs 0 when the shop has more than
// 50 products and the spoken one isn't among the first 50 the Billing page loaded.
//
// Correct behaviour asserted: the voice line is priced at the catalog price (Rs 28), or the
// bill can't be saved with a Rs 0 catalog line. Fails if a Rs 0 line is saved.
import {
  WEB, createFirm, createProduct, pool, launch, newContext, signIn, shot, verdict, run, mockVoice, voiceItem, until, sleep,
  openPayment,
} from './lib.mjs';

const ID = 'B5-1';

await run(ID, async () => {
  const f = await createFirm('b51');
  // 55 products that sort (by name, as GET /products does) before "Tata Salt 1kg".
  await pool([...Array(55).keys()], 8, (i) => createProduct(f.owner, `Aa Filler ${String(i + 1).padStart(2, '0')}`, 10, 100));
  const salt = await createProduct(f.owner, 'Tata Salt 1kg', 28, 100);
  const firstPage = await f.owner.get('/products?page=0&size=50');
  const saltInFirst50 = firstPage.content.some((p) => p.id === salt.id);

  const browser = await launch({ voice: true });
  try {
    const ctx = await newContext(browser);
    await ctx.grantPermissions(['microphone'], { origin: WEB });
    const page = await ctx.newPage();
    const voice = await mockVoice(page);
    await signIn(page, f.email, f.password);
    await page.goto(WEB + '/billing');
    await page.getByText('Aa Filler 01', { exact: true }).waitFor();
    const saltCardVisible = await page.getByText('Tata Salt 1kg', { exact: true }).count();

    // Mic → Start listening (fake microphone), the page opens the (mocked) voice socket.
    await page.getByRole('button', { name: 'Voice billing' }).click();
    await until(() => voice.sockets.length >= 1, 10000, 'voice socket');
    await page.getByRole('button', { name: 'Stop Listening' }).waitFor();
    const sock = voice.sockets[0];

    // "do Tata Salt": interim match first, then the final result — no price spoken, as the
    // server's parser gives (price null unless one was said).
    const item = voiceItem(salt, { quantity: 2, spoken: 'do tata salt' });
    voice.send(sock, { type: 'interim_result', text: 'do tata salt', products: [{ ...item }] });
    await sleep(400);
    voice.send(sock, { type: 'result', text: 'do tata salt', products: [item] });

    const qtyInput = page.getByLabel('Quantity for Tata Salt 1kg');
    await qtyInput.waitFor();
    await sleep(300);
    const qty = await qtyInput.inputValue();
    // The cart line: its row holds the name, the price line ("Rs. 28.00 / PC") and the quantity.
    const lineRow = qtyInput.locator('xpath=ancestor::div[contains(@class,"items-start")][1]');
    const lineText = (await lineRow.innerText()).replace(/\s+/g, ' ');
    await shot(page, 'b5-1-voice-zero-price-cart');

    // Close the voice panel and save the bill as it stands (cash, payment untouched).
    await page.getByRole('button', { name: 'Stop Listening' }).click();
    await page.locator('h3:has-text("Voice Command") + button').click();
    // Since 11 Nov 2026 Save Bill is in the Payment sheet; a line with no price keeps Payment off.
    const saveBtn = page.getByRole('button', { name: 'Save Bill' });
    const paymentOn = await page.getByTestId('billing-payment').isEnabled();
    if (paymentOn) await openPayment(page);
    const saveEnabled = paymentOn && await saveBtn.isEnabled();
    let saved = null;
    if (saveEnabled) {
      const [resp] = await Promise.all([
        page.waitForResponse((r) => r.url().includes('/api/v1/bills') && r.request().method() === 'POST'),
        saveBtn.click(),
      ]);
      saved = await resp.json();
      await sleep(500);
      await shot(page, 'b5-1-voice-zero-price-saved');
    }

    const bill = saved ? await f.owner.get(`/bills/${saved.id}`) : null;
    const line = bill?.items?.find((i) => i.productId === salt.id);
    const saltAfter = await f.owner.get(`/products/${salt.id}`);
    const details = {
      saltInFirst50ProductsLoaded: saltInFirst50,
      saltCardShownInGrid: saltCardVisible > 0,
      voiceSockets: voice.sockets.length,
      cartLine: lineText,
      cartQty: qty,
      saveButtonEnabled: saveEnabled,
      savedBill: bill && { id: bill.id, billNumber: bill.billNumber, totalAmount: bill.totalAmount, line: line && { unitPrice: line.unitPrice, quantity: line.quantity, totalPrice: line.totalPrice } },
      stock: { before: 100, after: saltAfter.stockQuantity },
      catalogPrice: salt.sellingPrice,
    };
    if (!saved) {
      verdict(ID, true, `Save was blocked for the voice line (${lineText}); no Rs 0 bill could be saved.`, details);
    } else {
      const correct = Number(line?.unitPrice) === Number(salt.sellingPrice);
      verdict(ID, correct,
        correct
          ? `Voice line saved at the catalog price Rs ${line.unitPrice}.`
          : `Bill ${bill.billNumber} saved with Tata Salt 1kg x${line?.quantity} at unit price Rs ${line?.unitPrice} (catalog Rs ${salt.sellingPrice}), total Rs ${bill.totalAmount}; stock ${100} -> ${saltAfter.stockQuantity}.`,
        details);
    }
  } finally {
    await browser.close();
  }
});
