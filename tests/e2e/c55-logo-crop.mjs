// C55 (26 Nov 2026): Adjust logo in Settings (owner). A logo picked in Settings opens a crop window first:
// a square frame on the photo, moved by dragging, sized by its corners, Size, scrolling or the keyboard,
// with live previews of the logo on a bill, in the top bar and on a receipt; Save uploads only the
// frame's square, 512 × 512, on white. (A photo of a logo on paper on a table came out tiny on bills.)
//
// The photo is made here: 1200 × 600, beige, with a navy 200 × 200 "mark" at (500, 150). The upload's
// storage is stood in for with page.route (the checks have no storage), so the saved bytes are read back.
// Asserted:
//   1. Picking it opens "Adjust logo" with the frame a square as tall as the photo, in the middle; the bill
//      preview shows navy in the middle and beige at its corners. Cancel closes it and uploads nothing.
//   2. Size 16.5% and a drag put the frame inside the mark: every corner and the middle of the preview are
//      navy. The arrow keys move the frame (→ then ← back).
//   3. Save uploads once: a 512 × 512 picture, navy at its corners and middle; the window closes, the toast
//      says "Shop logo updated" and Settings shows the new logo.
//   4. Whole photo puts all of it in the frame: white above, beige at the side, navy in the middle.
//   5. A file that isn't a picture is refused with a message and opens nothing.
//   6. At phone width (390 px) the window, its photo and Save fit the screen.
import zlib from 'node:zlib';
import { createFirm, launch, newContext, run, shot, signIn, sleep, verdict, WEB } from './lib.mjs';

const ID = 'C55';
const W = 1200, H = 600;
const NAVY = [27, 42, 74], BEIGE = [239, 230, 212];
const MARK = { x: 500, y: 150, s: 200 };

/** An RGB PNG of w × h, each pixel from paint(x, y). */
function png(w, h, paint) {
  const raw = Buffer.alloc((w * 3 + 1) * h);
  for (let y = 0; y < h; y++) {
    const row = y * (w * 3 + 1);
    for (let x = 0; x < w; x++) raw.set(paint(x, y), row + 1 + x * 3);
  }
  const chunk = (type, data) => {
    const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
    const crc = Buffer.alloc(4); crc.writeUInt32BE(zlib.crc32(Buffer.concat([Buffer.from(type), data])) >>> 0);
    return Buffer.concat([len, Buffer.from(type), data, crc]);
  };
  const ihdr = Buffer.alloc(13); ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr.set([8, 2, 0, 0, 0], 8);
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}
const PHOTO = png(W, H, (x, y) => (x >= MARK.x && x < MARK.x + MARK.s && y >= MARK.y && y < MARK.y + MARK.s ? NAVY : BEIGE));
const near = (px, want, tol = 22) => !!px && want.every((v, i) => Math.abs(px[i] - v) <= tol);

/** The bill preview's pixels at its corners (3 px in) and middle. */
const previewPixels = (page) => page.getByTestId('logo-preview-bill').evaluate((c) => {
  const g = c.getContext('2d'); const n = c.width; const at = (x, y) => [...g.getImageData(x, y, 1, 1).data.slice(0, 3)];
  return { tl: at(3, 3), tr: at(n - 4, 3), bl: at(3, n - 4), br: at(n - 4, n - 4), mid: at(n / 2, n / 2), left: at(3, n / 2) };
});

/** The file part of a multipart body. */
function filePart(body, contentType) {
  const boundary = '--' + /boundary=([^;]+)/.exec(contentType)[1];
  const start = body.indexOf('\r\n\r\n', body.indexOf('Content-Type: image/')) + 4;
  const end = body.indexOf('\r\n' + boundary, start);
  const type = /Content-Type: (image\/[a-z]+)/.exec(body.subarray(0, start).toString('latin1'))[1];
  return { type, bytes: body.subarray(start, end) };
}

await run(ID, async () => {
  const f = await createFirm('c55');
  const profile = await f.owner.get('/auth/me');
  const saved = JSON.parse(JSON.stringify(profile, (k, v) => (k === 'logoUrl' ? 'https://logo.test/saved' : v)));

  const browser = await launch();
  const problems = [];
  const seen = {};
  const uploads = [];
  try {
    const ctx = await newContext(browser);
    await ctx.route('**/api/v1/media/shop-logo', async (route) => {
      if (route.request().method() !== 'POST') return route.continue();
      uploads.push(filePart(route.request().postDataBuffer(), route.request().headers()['content-type']));
      await route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(saved) });
    });
    await ctx.route('https://logo.test/**', (route) => {
      const last = uploads[uploads.length - 1];
      return last ? route.fulfill({ status: 200, contentType: last.type, body: last.bytes }) : route.abort();
    });
    const page = await ctx.newPage();
    await signIn(page, f.email, f.password);
    await page.goto(`${WEB}/settings?section=business`);
    const input = page.getByTestId('shop-logo-input');
    await input.waitFor({ state: 'attached', timeout: 20000 });
    const dialog = page.getByRole('dialog').filter({ has: page.getByRole('heading', { name: 'Adjust logo' }) });
    const stage = dialog.getByTestId('logo-crop-stage');
    const frame = dialog.getByTestId('logo-crop-frame');
    const pick = async () => {
      await input.setInputFiles({ name: 'logo.png', mimeType: 'image/png', buffer: PHOTO });
      await frame.waitFor({ timeout: 10000 });
      await sleep(300);
    };

    // 1.
    await pick();
    const st = await stage.boundingBox();
    const fr = await frame.boundingBox();
    const S = st.width;
    seen.start = { stage: Math.round(S), frame: [fr.x - st.x, fr.y - st.y, fr.width].map(Math.round) };
    if (Math.abs(fr.width - S / 2) > 2 || Math.abs(fr.x - st.x - S / 4) > 2 || Math.abs(fr.y - st.y - S / 4) > 2) {
      problems.push(`the frame started at ${JSON.stringify(seen.start)}, not a square of ${S / 2} in the middle`);
    }
    seen.startPreview = await previewPixels(page);
    if (!near(seen.startPreview.mid, NAVY) || !near(seen.startPreview.tl, BEIGE)) problems.push(`the first preview: ${JSON.stringify(seen.startPreview)}`);
    await shot(page, 'c55-opened');
    await dialog.getByRole('button', { name: 'Cancel' }).click();
    await dialog.waitFor({ state: 'detached', timeout: 5000 }).catch(() => problems.push("Cancel didn't close the window"));
    if (uploads.length) problems.push('Cancel uploaded something');

    // 2.
    await pick();
    await dialog.getByRole('slider', { name: 'Size' }).fill('16.5');
    await sleep(200);
    const k = S / W; // screen pixels per photo pixel (the stage is the photo's long side)
    const box = await frame.boundingBox();
    const from = { x: box.x + box.width / 2, y: box.y + box.height / 2 };
    // The mark's middle on the stage: the photo sits (W - H) / 2 down in the square stage.
    const to = { x: st.x + (MARK.x + MARK.s / 2) * k, y: st.y + ((W - H) / 2 + MARK.y + MARK.s / 2) * k };
    await page.mouse.move(from.x, from.y);
    await page.mouse.down();
    await page.mouse.move(to.x, to.y, { steps: 8 });
    await page.mouse.up();
    await sleep(200);
    seen.onMark = await previewPixels(page);
    if (!['tl', 'tr', 'bl', 'br', 'mid'].every((p) => near(seen.onMark[p], NAVY))) problems.push(`on the mark the preview is ${JSON.stringify(seen.onMark)}`);
    const before = await frame.boundingBox();
    await frame.focus();
    await page.keyboard.press('ArrowRight');
    const moved = await frame.boundingBox();
    await page.keyboard.press('ArrowLeft');
    const back = await frame.boundingBox();
    seen.keys = { right: Math.round(moved.x - before.x), back: Math.round(back.x - before.x), step: Math.round(W * 0.02 * k) };
    if (Math.abs(seen.keys.right - seen.keys.step) > 1 || Math.abs(seen.keys.back) > 1) problems.push(`the arrow keys: ${JSON.stringify(seen.keys)}`);
    await shot(page, 'c55-on-the-mark');

    // 3.
    await dialog.getByRole('button', { name: 'Save logo' }).click();
    await dialog.waitFor({ state: 'detached', timeout: 10000 }).catch(() => problems.push("Save didn't close the window"));
    seen.uploads = uploads.length;
    if (uploads.length !== 1) problems.push(`Save uploaded ${uploads.length} times`);
    if (uploads[0]) {
      seen.saved = await page.evaluate(async ({ b64, type }) => {
        const bytes = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
        const bmp = await createImageBitmap(new Blob([bytes], { type }));
        const c = document.createElement('canvas'); c.width = bmp.width; c.height = bmp.height;
        const g = c.getContext('2d'); g.drawImage(bmp, 0, 0);
        const at = (x, y) => [...g.getImageData(x, y, 1, 1).data.slice(0, 3)];
        const n = bmp.width;
        return { type, w: bmp.width, h: bmp.height, tl: at(6, 6), br: at(n - 7, n - 7), mid: at(n / 2, n / 2) };
      }, { b64: uploads[0].bytes.toString('base64'), type: uploads[0].type });
      if (seen.saved.w !== 512 || seen.saved.h !== 512 || !['tl', 'br', 'mid'].every((p) => near(seen.saved[p], NAVY, 30))) {
        problems.push(`the saved logo: ${JSON.stringify(seen.saved)}`);
      }
    }
    seen.toast = await page.getByText('Shop logo updated').first().isVisible().catch(() => false);
    if (!seen.toast) problems.push('no "Shop logo updated"');
    seen.shown = await page.locator('img[src="https://logo.test/saved"]').count();
    if (!seen.shown) problems.push("Settings doesn't show the new logo");

    // 4.
    await pick();
    await dialog.getByRole('button', { name: 'Whole photo' }).click();
    await sleep(200);
    seen.whole = await previewPixels(page);
    if (!near(seen.whole.tl, [255, 255, 255], 6) || !near(seen.whole.left, BEIGE) || !near(seen.whole.mid, NAVY)) problems.push(`Whole photo: ${JSON.stringify(seen.whole)}`);
    await shot(page, 'c55-whole-photo');
    await dialog.getByRole('button', { name: 'Cancel' }).click();

    // 5.
    await input.setInputFiles({ name: 'notes.txt', mimeType: 'text/plain', buffer: Buffer.from('not a picture') });
    seen.refused = await page.getByText('Use a PNG, JPG or WebP image.').first().isVisible({ timeout: 5000 }).catch(() => false);
    await sleep(300);
    if (!seen.refused || (await dialog.count())) problems.push(`a text file: message ${seen.refused}, window ${await dialog.count()}`);

    // 6.
    const phone = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const p2 = await phone.newPage();
    await signIn(p2, f.email, f.password);
    await p2.goto(`${WEB}/settings?section=business`);
    await p2.getByTestId('shop-logo-input').setInputFiles({ name: 'logo.png', mimeType: 'image/png', buffer: PHOTO });
    const d2 = p2.getByRole('dialog').filter({ has: p2.getByRole('heading', { name: 'Adjust logo' }) });
    await d2.getByTestId('logo-crop-frame').waitFor({ timeout: 10000 });
    await sleep(300);
    seen.phone = await d2.evaluate((overlay) => {
      const r = (el) => el.getBoundingClientRect();
      const stage = r(overlay.querySelector('[data-testid="logo-crop-stage"]'));
      const outside = [...overlay.querySelectorAll('button,input,canvas')].filter((el) => { const b = r(el); return b.width > 0 && (b.left < -0.5 || b.right > innerWidth + 0.5); }).length;
      return { stage: Math.round(stage.width), outside, sideways: document.documentElement.scrollWidth > innerWidth };
    });
    const saveBtn = d2.getByRole('button', { name: 'Save logo' });
    await saveBtn.scrollIntoViewIfNeeded();
    seen.phoneSave = await saveBtn.isVisible();
    if (seen.phone.stage < 300 || seen.phone.outside || seen.phone.sideways || !seen.phoneSave) problems.push(`at 390 px: ${JSON.stringify(seen.phone)}, Save ${seen.phoneSave}`);
    await shot(p2, 'c55-phone');
  } finally {
    await browser.close();
  }

  verdict(ID, problems.length === 0, problems.length === 0
    ? 'Picking a 1200 × 600 photo opened Adjust logo with a 600 × 600 square in the middle and live previews; Cancel uploaded nothing. Size and a drag put the frame on the navy mark (every preview corner navy), and the arrow keys moved it by 2% and back. Save uploaded once: 512 × 512, navy at its corners and middle; the window closed, "Shop logo updated" showed and Settings showed it. Whole photo gave white above, beige at the side and navy in the middle. A text file was refused with a message and opened nothing. At 390 px the window, its photo and Save fit the screen.'
    : problems.join('; '), seen);
});
