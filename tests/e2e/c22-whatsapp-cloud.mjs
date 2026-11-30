// C22: bills on WhatsApp from the firm's own number (Meta's WhatsApp Cloud API, 30 Oct 2026).
//
// Correct behaviour asserted:
// - Not connected (any server): the bill panel shows no WhatsApp-from-your-number block, and its
//   WhatsApp button still shares the old way (wa.me with the customer's number and the bill link).
//   At 390 px Settings (with its WhatsApp section, when there is one) and the bill panel fit the screen.
// - The profile's features.whatsapp says whether WhatsApp is set up on the server.
// - Default run (no WhatsApp keys; owner, 30 Oct 2026: "not needed, just a dead placeholder"): Settings
//   has no WhatsApp section at all (no heading, no "isn't set up" note), the admin console's firm page
//   no WhatsApp card, and the browser reads nothing about it (no /whatsapp, /bills/{id}/whatsapp or
//   /admin/merchants/{id}/whatsapp) in Settings, the bill panel, its Print dialog or the admin console.
// - With E2E_WHATSAPP=1 ./run/start-server.sh (made-up keys; the server talks to this check's own
//   stand-in for Meta's Graph API on E2E_WHATSAPP_PORT, 8100 by default, so nothing reaches Meta):
//   (a) Settings → WhatsApp, not connected: its heading and line, "Connect WhatsApp", the INR currency note,
//       what changes on the WhatsApp Business app (Windows Desktop logged out), and "Use Meta's test number";
//   (b) "Use Meta's test number" connects (Test mode, the stand-in's number), the bill template waits for
//       Meta, and a signed template webhook makes it Approved; the QR code shows;
//   (c) there's no opt-in (owner, 30 Oct 2026): the customer form has no "OK to send bills on WhatsApp"
//       switch, and the customer carries no consent;
//   (d) a saved bill for that customer (who has a mobile and was never asked anything) goes by itself
//       (the stand-in gets the PDF upload and a munim_bill_v1 template to +91<mobile> with the test
//       token), its panel shows "WhatsApp: sent", and after a signed "delivered" status webhook it
//       shows "sent · delivered" without a reload; a forged webhook is 400;
//   (e) the customer replies STOP (a signed message webhook): Munim answers once, the next bill isn't
//       sent, and its panel shows "Not sent: the customer replied STOP" with "Send from my WhatsApp";
//   (f) the admin console's firm page shows the WhatsApp card with the test number;
//   (g) no "Send my bills" QR code on bills (owner, 22 Nov 2026): the connected firm's bill PDF has no
//       "Get your bills on WhatsApp" block and no wa.me link (read with pdftotext when it's installed).
import fs from 'node:fs';
import http from 'node:http';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import {
  API, DIR, WEB, createCustomer, createFirm, createProduct, launch, newContext, rand, run, shot, signIn, sleep, sql, until, verdict,
} from './lib.mjs';

const ID = 'C22';
const SECRETS = JSON.parse(fs.readFileSync(path.join(DIR, 'run', 'secrets.json'), 'utf8'));
const STAND_IN_PORT = Number(process.env.E2E_WHATSAPP_PORT || 8100);
const PHONE = { width: 390, height: 844 };
// A 1x1 PNG: the "QR code image" the stand-in's CDN serves.
const PNG = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');

/** The PDF's text (pdftotext), or null when pdftotext isn't installed. */
function pdfToText(bytes) {
  const candidates = ['/opt/homebrew/bin/pdftotext', '/usr/local/bin/pdftotext', path.join(os.homedir(), 'homebrew/bin/pdftotext')];
  const bin = candidates.find((p) => fs.existsSync(p));
  if (!bin) return null;
  const file = path.join(os.tmpdir(), `c22-${process.pid}.pdf`);
  fs.writeFileSync(file, bytes);
  try {
    return execFileSync(bin, [file, '-'], { encoding: 'utf8' });
  } finally {
    fs.rmSync(file, { force: true });
  }
}

/** Meta's Graph API, as far as Munim uses it: every call recorded. */
function startStandIn() {
  const calls = [];
  // The account's templates, as Meta keeps them: name → { id, status, category }.
  const templates = new Map();
  let n = 0;
  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      const body = Buffer.concat(chunks);
      const url = new URL(req.url, `http://127.0.0.1:${STAND_IN_PORT}`);
      const p = url.pathname.replace(/^\/v\d+\.\d+/, '');
      const call = { method: req.method, path: p, auth: req.headers.authorization ?? null, type: req.headers['content-type'] ?? null };
      let json = null;
      if ((req.headers['content-type'] ?? '').startsWith('application/json') && body.length) {
        try { json = JSON.parse(body.toString('utf8')); } catch { /* not json */ }
      }
      call.json = json;
      if ((req.headers['content-type'] ?? '').startsWith('multipart/form-data')) {
        const text = body.toString('latin1');
        call.multipart = { hasPdf: text.includes('%PDF-'), type: /name="type"\r\n\r\n([^\r]+)/.exec(text)?.[1] ?? null };
      }
      calls.push(call);
      const send = (status, obj) => { res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); };
      if (p === '/qr.png') { res.writeHead(200, { 'Content-Type': 'image/png' }); res.end(PNG); return; }
      if (req.method === 'GET' && /^\/\d+$/.test(p)) {
        return send(200, { id: p.slice(1), display_phone_number: '+1 555-010-0199', verified_name: 'Test Number', quality_rating: 'GREEN',
          status: 'CONNECTED', name_status: 'APPROVED', platform_type: 'CLOUD_API', whatsapp_business_manager_messaging_limit: 'TIER_250' });
      }
      if (p.endsWith('/subscribed_apps')) return send(200, { success: true });
      if (req.method === 'GET' && p.endsWith('/message_templates')) {
        const t = templates.get(url.searchParams.get('name'));
        return send(200, { data: t ? [{ ...t, name: url.searchParams.get('name'), language: 'en' }] : [] });
      }
      if (req.method === 'POST' && p.endsWith('/uploads')) return send(200, { id: 'upload:SESSION' + (++n) });
      if (req.method === 'POST' && p.startsWith('/upload:')) return send(200, { h: '4::HANDLE' + (++n) });
      if (req.method === 'POST' && p.endsWith('/message_templates')) {
        const t = { id: 'TPL' + (++n), status: 'PENDING', category: 'UTILITY' };
        templates.set(json?.name, t);
        return send(200, t);
      }
      if (req.method === 'POST' && p.endsWith('/message_qrdls')) {
        return send(200, { code: 'E2EQR' + n, prefilled_message: json?.prefilled_message, deep_link_url: 'https://wa.me/message/E2EQR' + n,
          qr_image_url: `http://127.0.0.1:${STAND_IN_PORT}/qr.png` });
      }
      if (req.method === 'POST' && p.endsWith('/media')) return send(200, { id: 'MEDIA' + (++n) });
      if (req.method === 'POST' && p.endsWith('/messages')) {
        const id = 'wamid.E2E' + (++n) + crypto.randomBytes(4).toString('hex');
        call.wamid = id;
        return send(200, { messaging_product: 'whatsapp', contacts: [{ input: json?.to, wa_id: String(json?.to ?? '').replace('+', '') }], messages: [{ id }] });
      }
      if (req.method === 'DELETE') return send(200, { success: true });
      return send(404, { error: { message: `Stand-in has no ${req.method} ${p}`, code: 100 } });
    });
  });
  return new Promise((resolve, reject) => {
    server.on('error', reject);
    server.listen(STAND_IN_PORT, '127.0.0.1', () => resolve({
      calls,
      /** Meta approves the template (then its webhook says so). */
      approve: (name) => { const t = templates.get(name); if (t) t.status = 'APPROVED'; },
      close: () => new Promise((r) => server.close(r)),
    }));
  });
}

/** A webhook delivery signed with the app secret, as Meta signs it (or forged). */
async function webhook(payload, forged = false) {
  const body = JSON.stringify(payload);
  const sig = crypto.createHmac('sha256', forged ? 'not-the-secret' : SECRETS.whatsappAppSecret).update(body).digest('hex');
  const res = await fetch(`${API}/api/v1/public/whatsapp/webhook`, {
    method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Hub-Signature-256': `sha256=${sig}` }, body,
  });
  return res.status;
}

/** No horizontal scroll at phone width. */
const fits = (page) => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1);

/** The page's reads of WhatsApp-from-the-firm's-number data (the old share's POST .../whatsapp/send isn't one). */
function watchWhatsAppReads(page) {
  const seen = [];
  page.on('request', (req) => {
    const p = new URL(req.url()).pathname;
    if (/^\/api\/v1\/(whatsapp(\/|$)|bills\/\d+\/whatsapp$|admin\/merchants\/\d+\/whatsapp$)/.test(p)) seen.push(`${req.method()} ${p}`);
  });
  return seen;
}

await run(ID, async () => {
  const f = await createFirm('c22');
  const r = rand();
  const mobile = '9' + String(crypto.randomInt(100000000, 999999999));
  const product = await createProduct(f.owner, `Basmati ${r}`, 430, 100);
  const customer = await createCustomer(f.owner, `Sharma Kirana ${r}`, mobile);
  const view = await f.owner.get('/whatsapp');
  const keyed = view.available && view.testAvailable;
  if (keyed && !SECRETS.whatsappAppSecret) throw new Error('The server has WhatsApp keys, but run/secrets.json has none: restart it with run/start-server.sh');
  // The light check the app goes by: the profile says whether WhatsApp is set up.
  const featureOk = (await f.owner.get('/auth/me')).features?.whatsapp === !!view.available;
  const details = { keyed, featureOk };
  let standIn = null;
  if (keyed) {
    standIn = await startStandIn();
    // Meta's test number is one firm's at a time: free it from earlier runs.
    sql("UPDATE whatsapp_connections SET status = 'DISCONNECTED' WHERE mode = 'TEST' AND status <> 'DISCONNECTED'");
  }

  const browser = await launch();
  try {
    const ctx = await newContext(browser);
    const page = await ctx.newPage();
    const settingsReads = watchWhatsAppReads(page);
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/settings`);
    const section = page.getByTestId('whatsapp-settings');

    let notSetUpOk = true, beforeOk = true, testOk = true, approvedOk = true, noSwitchOk = true, sentOk = true, deliveredOk = true, forgedOk = true,
      callsOk = true, stopOk = true, noBillQrOk = true;
    if (!keyed) {
      // No section at all: Owner-only Settings is up (its tiles, Online catalogue among them, 6 Nov 2026), and no
      // WhatsApp tile; ?section=whatsapp opens nothing either.
      await page.getByTestId('settings-item-catalogue').waitFor({ timeout: 15000 });
      await page.getByTestId('settings-item-account').waitFor({ timeout: 15000 });
      await sleep(1000);
      const tiles = await page.locator('[data-testid^="settings-item-"]').evaluateAll((els) => els.map((e) => e.dataset.testid.slice('settings-item-'.length)));
      const pageText = await page.locator('body').innerText();
      const tilesText = await page.getByTestId('settings-tiles').innerText();
      // The catalogue's own section, opened from its tile, has no WhatsApp in it either.
      await page.getByTestId('settings-item-catalogue').click();
      await page.getByTestId('settings-section-catalogue').getByRole('heading', { name: 'Online Catalogue' }).waitFor({ timeout: 15000 });
      await sleep(500);
      const catalogueText = await page.getByTestId('settings-section-catalogue').innerText();
      await page.goto(`${WEB}/settings?section=whatsapp`);
      await page.getByTestId('settings-tiles').waitFor({ timeout: 15000 });
      await sleep(800);
      const byAddress = await page.getByTestId('settings-section-whatsapp').count();
      const sections = await section.count();
      const headings = await page.getByRole('heading', { name: /whatsapp/i }).count();
      notSetUpOk = !tiles.includes('whatsapp') && byAddress === 0 && sections === 0 && headings === 0
        && !/whatsapp/i.test(tilesText) && !/whatsapp/i.test(catalogueText) && !pageText.includes("isn't set up on Munim yet")
        && !pageText.includes("Send bills from your shop's own WhatsApp number") && settingsReads.length === 0;
      details.settingsHidden = { tiles, byAddress, sections, headings, placeholder: pageText.includes("isn't set up on Munim yet"), reads: [...settingsReads] };
      await shot(page, 'c22-settings-no-whatsapp');
    } else {
      // The WhatsApp tile opens its section in the side panel (6 Nov 2026).
      await page.getByTestId('settings-item-whatsapp').click();
      await section.waitFor({ timeout: 15000 });
      await section.scrollIntoViewIfNeeded();
      // (a) Not connected: what it needs, before Meta's popup.
      const text = await section.innerText();
      beforeOk = /whatsapp/i.test(text) && text.includes("Send bills from your shop's own WhatsApp number")
        && text.includes('Connect WhatsApp') && text.includes('INR') && text.includes('Windows') && text.includes("Use Meta's test number");
      details.before = beforeOk;
      await shot(page, 'c22-settings-before');

      // (b) Meta's test number.
      await section.getByRole('button', { name: "Use Meta's test number" }).click();
      await section.getByText('Test mode').waitFor({ timeout: 20000 });
      const connected = await section.innerText();
      testOk = connected.includes('+1 555-010-0199') && connected.includes("Waiting for Meta's approval") && connected.includes('wa.me/message/');
      details.testConnected = testOk;
      const conn = (await f.owner.get('/whatsapp')).connection;
      const row = sql(`SELECT waba_id || ',' || COALESCE(template_id, '') FROM whatsapp_connections WHERE shop_id = ${f.shopId}`).split(',');
      standIn.approve('munim_bill_v1');
      const status = await webhook({ object: 'whatsapp_business_account', entry: [{ id: row[0], time: Math.floor(Date.now() / 1000),
        changes: [{ field: 'message_template_status_update', value: { event: 'APPROVED', message_template_id: row[1],
          message_template_name: 'munim_bill_v1', message_template_language: 'en', reason: 'NONE', message_template_category: 'UTILITY' } }] }] });
      await section.getByRole('button', { name: 'Check status' }).click();
      await sleep(1200);
      approvedOk = status === 200 && (await section.innerText()).includes('Approved') && !!conn?.qrImage;
      details.templateApproved = { status, approvedOk };
      await shot(page, 'c22-settings-connected');

      // (c) No opt-in: the customer form has no WhatsApp switch, and the customer no consent.
      // The firm is new: its one customer is ours.
      await page.goto(`${WEB}/customers`);
      await page.getByText(`Sharma Kirana ${r}`).first().waitFor({ timeout: 15000 });
      await page.getByRole('button', { name: 'Edit Customer' }).first().click();
      const dialog = page.getByRole('dialog', { name: 'Edit Customer' });
      await dialog.waitFor({ timeout: 10000 });
      await dialog.locator('#customer-city').waitFor({ timeout: 10000 });
      const switches = await dialog.getByRole('switch').count();
      const formText = await dialog.innerText();
      await shot(page, 'c22-customer-form');
      await dialog.getByRole('button', { name: 'Cancel' }).click();
      await dialog.waitFor({ state: 'detached', timeout: 10000 });
      const saved = await f.owner.get(`/customers/${customer.id}`);
      noSwitchOk = switches === 0 && !formText.includes('OK to send bills') && !('whatsappOptIn' in saved) && !('whatsappOptInHow' in saved);
      details.noOptIn = { switches, mentioned: formText.includes('OK to send bills'), fields: Object.keys(saved).filter((k) => k.startsWith('whatsapp')) };

      // (d) A saved bill goes by itself; the panel shows sent, then delivered after Meta's webhook.
      const bill = await f.owner.post('/bills', { customerId: customer.id, items: [{ productId: product.id, quantity: 2 }], paidAmount: 0 });
      const sentCall = await until(() => standIn.calls.find((c) => c.path.endsWith('/messages')), 15000, 'the send');
      const upload = standIn.calls.find((c) => c.path.endsWith('/media'));
      callsOk = !!sentCall && sentCall.auth === `Bearer ${SECRETS.whatsappTestToken}` && sentCall.json?.to === `+91${mobile}`
        && sentCall.json?.type === 'template' && sentCall.json?.template?.name === 'munim_bill_v1'
        && sentCall.json?.template?.components?.[0]?.parameters?.[0]?.type === 'document'
        && !!upload?.multipart?.hasPdf && upload?.multipart?.type === 'application/pdf';
      details.standIn = { to: sentCall?.json?.to, type: sentCall?.json?.type, template: sentCall?.json?.template?.name, pdf: upload?.multipart };
      // (g) The connected firm's bill PDF: no "Send my bills" QR block, no wa.me link (owner, 22 Nov 2026).
      const pdfRes = await fetch(`${API}/api/v1/bills/${bill.id}/pdf`, { headers: { Cookie: f.owner.cookie, 'X-Shop-Id': String(f.owner.shopId) } });
      const pdfBytes = Buffer.from(await pdfRes.arrayBuffer());
      const pdfText = pdfToText(pdfBytes);
      noBillQrOk = pdfRes.status === 200 && pdfBytes.subarray(0, 5).toString() === '%PDF-'
        && (pdfText == null || (pdfText.includes(bill.billNumber) && !/Get your bills on WhatsApp|Scan this code|wa\.me/.test(pdfText)));
      details.billPdf = { status: pdfRes.status, text: pdfText == null ? 'pdftotext not installed: only the file checked' : pdfText.replace(/\s+/g, ' ').slice(0, 200), noBillQrOk };
      await page.goto(`${WEB}/bills?bill=${bill.id}`);
      const panel = page.getByRole('dialog', { name: `Bill ${bill.billNumber}` });
      const wa = panel.getByTestId('bill-whatsapp');
      await wa.waitFor({ timeout: 15000 });
      await until(async () => (await wa.innerText()).toLowerCase().includes('sent'), 15000, '"sent" on the bill');
      sentOk = true;
      await shot(page, 'c22-bill-sent');
      const phoneId = sql(`SELECT phone_number_id FROM whatsapp_connections WHERE shop_id = ${f.shopId}`);
      const delivered = await webhook({ object: 'whatsapp_business_account', entry: [{ id: row[0], changes: [{ field: 'messages', value: {
        messaging_product: 'whatsapp', metadata: { display_phone_number: '15550100199', phone_number_id: phoneId },
        statuses: [{ id: sentCall.wamid, status: 'delivered', timestamp: String(Math.floor(Date.now() / 1000)), recipient_id: `91${mobile}`,
          pricing: { billable: true, pricing_model: 'PMP', type: 'regular', category: 'utility' } }] } }] }] });
      // The panel reads it again by itself while the send is young: "delivered" lights up without a reload.
      const deliveredShown = await until(async () => (await panel.locator('[data-step="DELIVERED"][data-reached="true"]').count()) === 1,
        15000, '"delivered" on the bill').catch(() => false);
      sentOk = sentOk && (await panel.locator('[data-step="SENT"][data-reached="true"]').count()) === 1
        && (await panel.locator('[data-step="READ"][data-reached="false"]').count()) === 1;
      deliveredOk = delivered === 200 && !!deliveredShown;
      details.delivered = { status: delivered, shown: !!deliveredShown };
      await shot(page, 'c22-bill-delivered');
      forgedOk = (await webhook({ object: 'whatsapp_business_account', entry: [] }, true)) === 400;
      details.forgedRefused = forgedOk;

      // (e) The customer replies STOP: one answer, then the next bill doesn't go and its panel says why.
      const billSends = () => standIn.calls.filter((c) => c.path.endsWith('/messages') && c.json?.type !== 'text').length;
      const sendsBefore = billSends();
      const stopStatus = await webhook({ object: 'whatsapp_business_account', entry: [{ id: row[0], changes: [{ field: 'messages', value: {
        messaging_product: 'whatsapp', metadata: { display_phone_number: '15550100199', phone_number_id: phoneId },
        contacts: [{ profile: { name: 'Sharma ji' }, wa_id: `91${mobile}` }],
        messages: [{ from: `91${mobile}`, id: `wamid.IN${rand()}${rand()}`, timestamp: String(Math.floor(Date.now() / 1000)), type: 'text',
          text: { body: 'STOP' } }] } }] }] });
      const stopReply = await until(() => standIn.calls.find((c) => c.path.endsWith('/messages') && c.json?.type === 'text'), 15000, 'the STOP reply')
        .catch(() => null);
      const stoppedRow = sql(`SELECT whatsapp_stopped_at IS NOT NULL FROM customers WHERE id = ${customer.id}`);
      const stopBill = await f.owner.post('/bills', { customerId: customer.id, items: [{ productId: product.id, quantity: 1 }], paidAmount: 0 });
      await sleep(2500); // time for an automatic send, if one were going
      await page.goto(`${WEB}/bills?bill=${stopBill.id}`);
      const stopPanel = page.getByRole('dialog', { name: `Bill ${stopBill.billNumber}` });
      const stopWa = stopPanel.getByTestId('bill-whatsapp');
      await stopWa.waitFor({ timeout: 15000 });
      const notSentShown = await until(async () => (await stopWa.innerText()).includes('Not sent: the customer replied STOP'), 10000, '"Not sent" on the bill')
        .catch(() => false);
      const fallbackShown = await stopWa.getByRole('button', { name: 'Send from my WhatsApp' }).isVisible();
      const sendShown = await stopWa.getByRole('button', { name: 'Send on WhatsApp' }).count();
      await sleep(700); // the panel's slide-in, for the screenshot
      await shot(page, 'c22-bill-stopped');
      stopOk = stopStatus === 200 && stoppedRow === 't' && !!stopReply && String(stopReply.json?.text?.body ?? '').includes('START')
        && billSends() === sendsBefore && !!notSentShown && fallbackShown && sendShown === 0;
      details.stop = { status: stopStatus, stopped: stoppedRow, replied: !!stopReply, billSent: billSends() !== sendsBefore,
        notSentShown: !!notSentShown, fallbackShown, sendShown };
    }

    // Not connected: a firm without a number keeps the old share, exactly as before.
    const g = await createFirm('c22b');
    const gProduct = await createProduct(g.owner, `Atta ${r}`, 400, 50);
    const gCustomer = await createCustomer(g.owner, `Verma Stores ${r}`, '98765 43210');
    const gBill = await g.owner.post('/bills', { customerId: gCustomer.id, items: [{ productId: gProduct.id, quantity: 1 }], paidAmount: 0 });
    const desk = await newContext(browser);
    await desk.addInitScript(() => {
      window.__opened = [];
      window.open = () => {
        const fake = { closed: false, close() { this.closed = true; }, location: {} };
        Object.defineProperty(fake.location, 'href', { set(v) { window.__opened.push(v); }, get() { return ''; } });
        return fake;
      };
    });
    const dp = await desk.newPage();
    const panelReads = watchWhatsAppReads(dp);
    await signIn(dp, g.email, g.password);
    await dp.goto(`${WEB}/bills?bill=${gBill.id}`);
    const gPanel = dp.getByRole('dialog', { name: `Bill ${gBill.billNumber}` });
    await gPanel.getByRole('button', { name: 'WhatsApp' }).waitFor({ timeout: 15000 });
    await sleep(800);
    const noBlock = (await gPanel.getByTestId('bill-whatsapp').count()) === 0;
    await gPanel.getByRole('button', { name: 'WhatsApp' }).click();
    let opened = null;
    for (let i = 0; i < 40 && !opened; i++) { await sleep(200); opened = (await dp.evaluate(() => window.__opened))[0] ?? null; }
    const fallbackOk = noBlock && !!opened && opened.startsWith('https://wa.me/919876543210?text=') && decodeURIComponent(opened).includes('/b/');
    details.fallback = { noBlock, opened: opened?.slice(0, 60) };
    await shot(dp, 'c22-fallback-share');
    // Its Print dialog (bills carry no WhatsApp QR code since 22 Nov 2026: Print reads nothing about WhatsApp).
    await gPanel.getByRole('button', { name: 'Print', exact: true }).click();
    const printDialog = dp.getByRole('dialog', { name: 'Print bill' });
    await printDialog.waitFor({ timeout: 10000 });
    await sleep(800);
    await printDialog.getByRole('button', { name: 'Cancel' }).click();
    await printDialog.waitFor({ state: 'detached', timeout: 10000 });
    // Keys off: the panel and its Print dialog read nothing about WhatsApp; on: the panel asks for the bill's.
    const panelReadsOk = keyed ? panelReads.some((p) => p === `GET /api/v1/bills/${gBill.id}/whatsapp`) : panelReads.length === 0;
    details.panelReads = [...panelReads];

    // Phone width: Settings (its WhatsApp section, when there is one) and the bill panel fit.
    const phone = await newContext(browser, { viewport: PHONE, isMobile: true, hasTouch: true });
    const pp = await phone.newPage();
    await signIn(pp, f.email, f.password);
    await pp.goto(`${WEB}/settings`);
    let phoneNoSection = true;
    // On a phone Settings is a list; an item shows its section alone (6 Nov 2026).
    await pp.getByTestId('settings-menu').waitFor({ timeout: 15000 });
    if (keyed) {
      await pp.getByTestId('settings-item-whatsapp').click();
      await pp.getByTestId('whatsapp-settings').waitFor({ timeout: 15000 });
      await pp.getByTestId('whatsapp-settings').scrollIntoViewIfNeeded();
    } else {
      await pp.getByTestId('settings-item-account').waitFor({ timeout: 15000 });
      await sleep(600);
      phoneNoSection = (await pp.getByTestId('whatsapp-settings').count()) === 0
        && (await pp.getByTestId('settings-item-whatsapp').count()) === 0;
    }
    const settingsFits = await fits(pp);
    await shot(pp, 'c22-phone-settings');
    let panelFits = true;
    if (keyed) {
      const lastBill = (await f.owner.get('/bills?size=1')).content[0];
      await pp.goto(`${WEB}/bills?bill=${lastBill.id}`);
      const pw = pp.getByTestId('bill-whatsapp');
      await pw.waitFor({ timeout: 15000 });
      await pw.scrollIntoViewIfNeeded();
      panelFits = await fits(pp);
      await shot(pp, 'c22-phone-bill');
    }
    details.phone = { settingsFits, panelFits, noSection: phoneNoSection };

    // (f) The admin console's firm page: the WhatsApp card only when it's set up.
    const actx = await newContext(browser);
    const ap = await actx.newPage();
    const adminReads = watchWhatsAppReads(ap);
    await signIn(ap, SECRETS.adminEmail, SECRETS.adminPassword);
    await ap.goto(`${WEB}/admin/merchants/${f.shopId}`);
    await ap.getByText('Merchant profile').waitFor({ timeout: 20000 });
    await ap.getByRole('heading', { name: 'Payment history' }).waitFor({ timeout: 15000 });
    let adminOk;
    if (keyed) {
      const card = ap.getByTestId('admin-whatsapp');
      await card.waitFor({ timeout: 15000 });
      const cardText = await card.innerText();
      adminOk = cardText.includes('+1 555-010-0199') && cardText.includes("Meta's test number");
      await card.scrollIntoViewIfNeeded();
      await shot(ap, 'c22-admin-card');
    } else {
      await sleep(1000);
      const cards = await ap.getByTestId('admin-whatsapp').count();
      const noted = (await ap.locator('body').innerText()).includes('WHATSAPP_');
      adminOk = cards === 0 && !noted && adminReads.length === 0;
      details.adminHidden = { cards, noted, reads: [...adminReads] };
      await shot(ap, 'c22-admin-no-card');
    }
    details.admin = adminOk;
    await actx.close();

    const correct = featureOk && notSetUpOk && beforeOk && testOk && approvedOk && noSwitchOk && sentOk && deliveredOk && forgedOk && callsOk && stopOk
      && noBillQrOk && fallbackOk && panelReadsOk && settingsFits && panelFits && phoneNoSection && adminOk;
    verdict(ID, correct,
      correct
        ? (keyed
          ? 'Settings → WhatsApp explained the connection (INR, the Business app\'s changes) and connected Meta\'s test number; a signed template webhook approved the bill template; the customer form had no WhatsApp switch and the customer no consent; a saved bill for that customer went by itself as munim_bill_v1 with the PDF to +91' + mobile + ' (its PDF has no "Send my bills" QR code or wa.me link) and its panel showed "sent", then "sent · delivered" after the signed status webhook; a forged webhook was refused; after the customer replied STOP, Munim answered once, the next bill was not sent and its panel showed "Not sent: the customer replied STOP" with "Send from my WhatsApp"; a firm with no number kept the old wa.me share; the admin console\'s firm page showed the WhatsApp card; everything fits at 390 px.'
          : 'WhatsApp keys are off: the profile says so, Settings has no WhatsApp section at all (no heading, no "isn\'t set up" note), the admin console\'s firm page no WhatsApp card, and the browser read nothing about WhatsApp in Settings, the bill panel, its Print dialog or the admin console; the bill panel shows no firm-number block, the WhatsApp button still opens wa.me with the bill link, and it fits at 390 px. (Run with E2E_WHATSAPP=1 for the connect-and-send flow.)')
        : 'WhatsApp from the firm\'s number did not behave as expected.',
      details);
  } finally {
    await browser.close();
    if (standIn) await standIn.close();
  }
});
