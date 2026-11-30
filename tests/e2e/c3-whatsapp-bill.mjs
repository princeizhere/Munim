// C3: sharing a bill on WhatsApp (26 Oct 2026).
//
// Correct behaviour asserted:
// - Computer whose browser can't share files: the bill's WhatsApp button (its panel on the Bills
//   page) opens wa.me with the customer's number (91 + 10 digits) and a message ending in a link to
//   the bill on this address. Opened signed out, the link shows the bill, and its "Download PDF"
//   gives a real PDF.
// - Computer whose browser can (1 Nov 2026; Chrome on Windows here, its share stood in for): the
//   button hands the bill's PDF and the message to the share sheet, where the WhatsApp app is;
//   ⋯ More → Send WhatsApp link opens wa.me with the bill link, for WhatsApp Web.
// - Phone (Android): the button hands the bill's PDF (application/pdf, Bill-<number>.pdf) to the
//   share sheet, fetched on the tap (since 30 Oct 2026; iPhones fetch it before, when the bill opens).
import {
  createCustomer, createFirm, createProduct, launch, newContext, shot, signIn, verdict, run, rand, sleep, WEB,
} from './lib.mjs';

const ID = 'C3';
const ANDROID_UA = 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36';
const WINDOWS_UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36';

/** The share sheet, stood in for: it takes PDFs, and keeps what it was given (window.__shared). */
function standInShare() {
  window.__shared = null;
  navigator.canShare = (data) => !!data && Array.isArray(data.files) && data.files.every((x) => x.type === 'application/pdf');
  navigator.share = async (data) => {
    const file = data.files?.[0];
    const head = file ? new TextDecoder().decode((await file.arrayBuffer()).slice(0, 5)) : '';
    window.__shared = { name: file?.name, type: file?.type, size: file?.size, head, text: data.text ?? null };
  };
}

/** New tabs, stood in for: where each was sent is kept (window.__opened). */
function standInTabs() {
  window.__opened = [];
  window.open = () => {
    const fake = { closed: false, close() { this.closed = true; }, location: {} };
    Object.defineProperty(fake.location, 'href', { set(v) { window.__opened.push(v); }, get() { return ''; } });
    return fake;
  };
}

await run(ID, async () => {
  const f = await createFirm('c3');
  const r = rand();
  const product = await createProduct(f.owner, `Atta ${r}`, 430, 50);
  const customer = await createCustomer(f.owner, `Sharma Kirana ${r}`, '98765 43210');
  const bill = await f.owner.post('/bills', { customerId: customer.id, items: [{ productId: product.id, quantity: 2 }], paidAmount: 0 });

  const browser = await launch();
  try {
    // ── Computer whose browser can't share files: the customer's chat, with a link to the bill.
    const desk = await newContext(browser);
    await desk.addInitScript(standInTabs);
    await desk.addInitScript(() => { navigator.canShare = () => false; });
    const page = await desk.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/bills?bill=${bill.id}`);
    const deskPanel = page.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
    await deskPanel.getByRole('button', { name: 'WhatsApp' }).waitFor({ timeout: 15000 });
    await deskPanel.getByRole('button', { name: 'WhatsApp' }).click();
    let opened = null;
    for (let i = 0; i < 40 && !opened; i++) { await sleep(200); opened = (await page.evaluate(() => window.__opened))[0] ?? null; }
    const waOk = !!opened && opened.startsWith('https://wa.me/919876543210?text=');
    const message = opened ? decodeURIComponent(opened.split('text=')[1] ?? '') : '';
    const link = (message.match(/View or download: (\S+)/) ?? [])[1] ?? null;
    const linkOk = !!link && link.startsWith(new URL(page.url()).origin + '/b/');
    const messageOk = message.includes(bill.billNumber) && message.includes('Due: Rs. 860.00');

    // ── The link, opened by the customer (signed out).
    let linkPage = false, pdfOk = false;
    if (link) {
      const cust = await newContext(browser);
      const cp = await cust.newPage();
      await cp.goto(link);
      await cp.getByText(bill.billNumber).first().waitFor({ timeout: 15000 });
      linkPage = (await cp.locator('body').innerText()).includes(`Atta ${r}`);
      const href = await cp.getByRole('link', { name: 'Download PDF' }).getAttribute('href');
      const res = await cp.request.get(new URL(href, link).toString());
      const body = await res.body();
      pdfOk = res.status() === 200 && res.headers()['content-type'] === 'application/pdf' && body.subarray(0, 5).toString() === '%PDF-';
      await shot(cp, 'c3-bill-link');
    }

    // ── Computer whose browser can share files: the PDF and the message to the share sheet; the link from ⋯ More.
    const sharer = await newContext(browser, { userAgent: WINDOWS_UA });
    await sharer.addInitScript(standInShare);
    await sharer.addInitScript(standInTabs);
    const sp = await sharer.newPage();
    await signIn(sp, f.email, f.password);
    await sp.goto(`${WEB}/bills?bill=${bill.id}`);
    const sharePanel = sp.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
    await sharePanel.getByRole('button', { name: 'WhatsApp' }).waitFor({ timeout: 15000 });
    await sleep(1000); // the bill is read
    await sharePanel.getByRole('button', { name: 'WhatsApp' }).click();
    let deskShared = null;
    for (let i = 0; i < 25 && !deskShared; i++) { await sleep(200); deskShared = await sp.evaluate(() => window.__shared); }
    const deskOpenedOnShare = (await sp.evaluate(() => window.__opened)).length;
    const deskFileOk = !!deskShared && deskShared.type === 'application/pdf' && deskShared.head === '%PDF-' && deskShared.size > 1000
      && deskShared.name === `Bill-${bill.billNumber.replace(/[^A-Za-z0-9-]/g, '-')}.pdf` && (deskShared.text ?? '').includes(bill.billNumber)
      && deskOpenedOnShare === 0;
    await sharePanel.getByRole('button', { name: 'More actions' }).click();
    await sp.getByRole('menu', { name: 'More actions' }).getByRole('menuitem', { name: 'Send WhatsApp link' }).click();
    let deskLink = null;
    for (let i = 0; i < 40 && !deskLink; i++) { await sleep(200); deskLink = (await sp.evaluate(() => window.__opened))[0] ?? null; }
    const deskLinkOk = !!deskLink && deskLink.startsWith('https://wa.me/919876543210?text=')
      && decodeURIComponent(deskLink).includes(`${new URL(sp.url()).origin}/b/`);
    await shot(sp, 'c3-desk-share');

    // ── Phone: the PDF itself goes to the share sheet.
    const phone = await newContext(browser, { userAgent: ANDROID_UA, viewport: { width: 412, height: 915 }, isMobile: true, hasTouch: true });
    await phone.addInitScript(standInShare);
    const pp = await phone.newPage();
    await signIn(pp, f.email, f.password);
    await pp.goto(`${WEB}/bills?bill=${bill.id}`);
    const phonePanel = pp.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
    await phonePanel.getByRole('button', { name: 'WhatsApp' }).waitFor({ timeout: 15000 });
    await sleep(2500); // the bill is read (Android fetches the PDF when WhatsApp is tapped, iPhones when the bill opens)
    await phonePanel.getByRole('button', { name: 'WhatsApp' }).click();
    let shared = null;
    for (let i = 0; i < 25 && !shared; i++) { await sleep(200); shared = await pp.evaluate(() => window.__shared); }
    const fileOk = !!shared && shared.type === 'application/pdf' && shared.head === '%PDF-'
      && shared.name === `Bill-${bill.billNumber.replace(/[^A-Za-z0-9-]/g, '-')}.pdf` && shared.size > 1000;
    await shot(pp, 'c3-phone-share');

    const details = { opened, waOk, messageOk, link, linkOk, linkPage, pdfOk, deskShared, deskOpenedOnShare, deskFileOk, deskLink, deskLinkOk, shared, fileOk };
    const correct = waOk && messageOk && linkOk && linkPage && pdfOk && deskFileOk && deskLinkOk && fileOk;
    verdict(ID, correct,
      correct
        ? `Computer without file sharing: wa.me/919876543210 with the bill link; the link showed bill ${bill.billNumber} and downloaded its PDF. Computer with it: ${deskShared.name} and the message went to the share sheet, and ⋯ More → Send WhatsApp link opened wa.me with the bill link. Phone: ${shared.name} (${shared.size} bytes) went to the share sheet.`
        : 'WhatsApp sharing did not behave as expected.',
      details);
  } finally {
    await browser.close();
  }
});
