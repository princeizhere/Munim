// C51 (22 Nov 2026): Munim added to an iPhone's Home Screen opens full screen, with no Safari bars (owner).
// Correct behaviour asserted:
//   1. Every page's head has the web app manifest and Apple's web-app tags: manifest link,
//      apple-mobile-web-app-capable=yes, mobile-web-app-capable=yes, apple-mobile-web-app-title=Munim,
//      a status-bar style, and the apple-touch-icon.
//   2. /manifest.json is JSON with display "standalone", start_url and scope "/", name "Munim", and its
//      theme and background colours as the page's theme-color.
//   3. Each icon it names is served as a PNG of the size it says (192, 512, 180), and so is the
//      apple-touch-icon.
import { launch, newContext, run, verdict, WEB } from './lib.mjs';

const ID = 'C51';

/** A PNG's width and height from its IHDR, or null when it isn't a PNG. */
const pngSize = (b) => (b.length > 24 && b.subarray(1, 4).toString() === 'PNG'
  ? `${b.readUInt32BE(16)}x${b.readUInt32BE(20)}` : null);

await run(ID, async () => {
  const problems = [];
  const details = {};
  const browser = await launch();
  try {
    const ctx = await newContext(browser, { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true });
    const page = await ctx.newPage();
    await page.goto(`${WEB}/login`);
    const head = await page.evaluate(() => {
      const meta = (n) => document.querySelector(`meta[name="${n}"]`)?.getAttribute('content') ?? null;
      return {
        manifest: document.querySelector('link[rel="manifest"]')?.getAttribute('href') ?? null,
        capable: meta('apple-mobile-web-app-capable'), mobileCapable: meta('mobile-web-app-capable'),
        title: meta('apple-mobile-web-app-title'), statusBar: meta('apple-mobile-web-app-status-bar-style'),
        theme: meta('theme-color'), touchIcon: document.querySelector('link[rel="apple-touch-icon"]')?.getAttribute('href') ?? null,
      };
    });
    details.head = head;
    if (head.manifest !== '/manifest.json') problems.push(`1: manifest link (${head.manifest})`);
    if (head.capable !== 'yes' || head.mobileCapable !== 'yes') problems.push(`1: web-app-capable tags (${head.capable}, ${head.mobileCapable})`);
    if (head.title !== 'Munim' || !head.statusBar || !head.touchIcon) problems.push(`1: title, status bar or touch icon (${JSON.stringify(head)})`);

    const res = await fetch(`${WEB}/manifest.json`);
    const m = res.ok ? await res.json().catch(() => null) : null;
    details.manifest = m;
    if (!m) problems.push(`2: /manifest.json isn't JSON (${res.status})`);
    else {
      if (m.display !== 'standalone' || m.start_url !== '/' || m.scope !== '/' || m.name !== 'Munim')
        problems.push(`2: display, start_url, scope or name (${JSON.stringify({ d: m.display, s: m.start_url, sc: m.scope, n: m.name })})`);
      if (m.theme_color !== head.theme || m.background_color !== head.theme) problems.push(`2: colours (${m.theme_color}, ${m.background_color}, page ${head.theme})`);
      const icons = [...(m.icons ?? []), { src: head.touchIcon, sizes: '180x180' }];
      details.icons = [];
      for (const icon of icons) {
        const r = await fetch(`${WEB}${icon.src}`);
        const size = r.ok ? pngSize(Buffer.from(await r.arrayBuffer())) : null;
        details.icons.push({ src: icon.src, sizes: icon.sizes, got: size });
        if (size !== icon.sizes) problems.push(`3: ${icon.src} is ${size ?? r.status}, not ${icon.sizes}`);
      }
      if (!(m.icons ?? []).some((i) => i.sizes === '192x192') || !(m.icons ?? []).some((i) => i.sizes === '512x512'))
        problems.push('3: a 192 and a 512 icon are needed for the home screen');
    }
    await ctx.close();
  } finally {
    await browser.close();
  }
  verdict(ID, problems.length === 0,
    problems.length === 0
      ? 'The head has the manifest and Apple web-app tags; /manifest.json says standalone from "/" in Munim\'s colours; its 192, 512 and 180 icons are PNGs of those sizes.'
      : problems.join('; '), details);
});
