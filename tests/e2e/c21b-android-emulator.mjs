// C21b: the per-bill price double-tap on the real Chrome for Android, in the Android emulator (30 Oct 2026).
//
// C21 uses Playwright's phone emulation (WebKit and Chromium with touch). This one drives the Chrome
// app itself on an Android emulator. Playwright only reads the page over Chrome's DevTools socket
// (`adb forward`) and fills the sign-in form; every tap on the Billing page is an OS-level touch,
// `adb shell input motionevent DOWN/UP` through Android's input system, as a finger's would be.
// CSS px become screen px through devicePixelRatio and the page's place on the screen (under the
// status bar and Chrome's toolbar, and the visual viewport's pan while the keyboard is up), and
// each tap is checked against where it landed (a trusted "touch" pointerdown on the element aimed at).
//
// Not in run-all.mjs. Without a running emulator (or ANDROID_SERIAL device) it skips, exit 0.
// C21B_BROWSER=org.chromium.chrome runs it on a Chromium snapshot build instead of Chrome.
// How to run: tests/e2e/README.md, "C21b on an Android emulator".
// Screenshots: shots/c21-android-real-api<level>[-chromium]-*.png.
//
// Correct behaviour asserted, as the Owner on a Rs 430 bill line:
// (a) Two taps ~100 ms apart on the price open the price box: focused, old price selected, the
//     on-screen keyboard up for a number (Android inputType number + decimal), the page at zoom 1 with
//     no text selected. `input text 400` and Enter (`input keyevent 66`) keep Rs 400; the keyboard goes.
// (b) Two taps, `input text 410`, then a tap elsewhere (the "Active Bill" heading) keep Rs 410.
// (c) Two taps, then 4, 2, 0 and Go tapped on Gboard's own keys (the keyboard's own typing) keep Rs 420.
// (d) One tap, and two taps 700 ms apart, open nothing; + and − change the quantity (2, then 1).
// (e) A Cashier's two taps on the same line open nothing, and their price has no double-click hint.
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { chromium } from 'playwright';
import {
  Api, createFirm, createProduct, verdict, run, rand, sleep, WEB, WEB_PORT, SHOTS, RESULTS,
} from './lib.mjs';

const ID = 'C21b';
const HINT = 'Double-click to change the price for this bill';
/** The browser app: Chrome by default; C21B_BROWSER=org.chromium.chrome for a Chromium snapshot build (README). */
const CHROME = process.env.C21B_BROWSER || 'com.android.chrome';
const BROWSER = CHROME === 'com.android.chrome' ? 'Chrome' : CHROME === 'org.chromium.chrome' ? 'Chromium' : CHROME;
const SDK = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT || path.join(os.homedir(), 'Library/Android/sdk');
const ADB = process.env.ADB || (fs.existsSync(path.join(SDK, 'platform-tools', 'adb')) ? path.join(SDK, 'platform-tools', 'adb') : 'adb');

function skip(why) {
  const how = 'Start one first (README.md, "C21b on an Android emulator"): '
    + '~/Library/Android/sdk/emulator/emulator -avd munim_pixel8_api35 -no-window -no-audio -no-boot-anim &';
  console.log(`\n[${ID}] SKIPPED\n  ${why}\n  ${how}`);
  fs.writeFileSync(path.join(RESULTS, ID + '.json'), JSON.stringify({ id: ID, verdict: 'SKIPPED', evidence: why, at: new Date().toISOString() }, null, 2));
  process.exit(0);
}

/** The emulator (or ANDROID_SERIAL's device) to use, or null. */
function pickDevice() {
  let out;
  try {
    out = execFileSync(ADB, ['devices'], { encoding: 'utf8', timeout: 15000 });
  } catch {
    return null;
  }
  const ready = out.split('\n').map((l) => l.trim().split(/\s+/)).filter((p) => p[1] === 'device').map((p) => p[0]);
  if (process.env.ANDROID_SERIAL) return ready.includes(process.env.ANDROID_SERIAL) ? process.env.ANDROID_SERIAL : null;
  return ready.find((s) => s.startsWith('emulator-')) ?? null;
}

const SERIAL = pickDevice();
if (!SERIAL) skip(`No Android emulator is running (adb: ${ADB}).`);

const adb = (...args) => execFileSync(ADB, ['-s', SERIAL, ...args], { encoding: 'utf8', timeout: 60000 });
const sh = (cmd) => adb('shell', cmd);
const prop = (name) => sh(`getprop ${name}`).trim();

/**
 * A screenshot of the device's screen (status bar, Chrome's toolbar and keyboard included):
 * shots/c21-android-real-api<level>-<name>.png, so runs on two Android versions keep both sets.
 */
function screencap(name) {
  const buf = execFileSync(ADB, ['-s', SERIAL, 'exec-out', 'screencap', '-p'], { maxBuffer: 64 << 20, timeout: 30000 });
  const app = CHROME === 'com.android.chrome' ? '' : '-chromium';
  const file = path.join(SHOTS, `c21-android-real-api${prop('ro.build.version.sdk')}${app}-${name}.png`);
  fs.writeFileSync(file, buf);
  return path.relative(path.dirname(SHOTS), file);
}

/**
 * The screen's accessibility nodes (uiautomator): [{ text, desc, id, pkg, bounds: [x1, y1, x2, y2] }].
 * `windows`: every window, the on-screen keyboard's keys included (not only the app in front).
 */
function uiNodes({ windows = false } = {}) {
  for (let i = 0; i < 3; i++) {
    try {
      sh(`uiautomator dump${windows ? ' --windows' : ''} /sdcard/c21b-ui.xml >/dev/null 2>&1`);
      const xml = sh('cat /sdcard/c21b-ui.xml');
      return [...xml.matchAll(/<node [^>]*>/g)].map(([n]) => {
        const at = (k) => (new RegExp(` ${k}="([^"]*)"`).exec(n) || [])[1] ?? '';
        const b = /bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/.exec(n);
        return { text: at('text'), desc: at('content-desc'), id: at('resource-id'), pkg: at('package'), bounds: b ? b.slice(1).map(Number) : null };
      });
    } catch { /* screen busy: try again */ }
  }
  return [];
}

/**
 * The on-screen keyboard: up or not, and the field it's typing into as Android sees it
 * (InputMethodManager's mCurrentEditorInfo): its inputType (class number, decimal) and Enter action.
 */
function keyboard() {
  const d = sh('dumpsys input_method');
  const shown = /mInputShown=true/.test(d);
  const m = /mCurrentEditorInfo:\s*inputType=0x([0-9a-f]+) imeOptions=0x([0-9a-f]+)/.exec(d);
  if (!m) return { shown, inputType: null, kind: null, action: null };
  const t = parseInt(m[1], 16);
  const o = parseInt(m[2], 16);
  const cls = ({ 1: 'text', 2: 'number', 3: 'phone', 4: 'datetime' })[t & 0xf] ?? 'none';
  const kind = cls === 'number' ? `number${t & 0x2000 ? '+decimal' : ''}${t & 0x1000 ? '+signed' : ''}` : cls;
  const action = ({ 1: 'none', 2: 'go', 3: 'search', 4: 'send', 5: 'next', 6: 'done', 7: 'previous' })[o & 0xff] ?? 'unspecified';
  return { shown, inputType: '0x' + m[1], kind, action };
}

/** Gboard's keys on screen by label ("4", "0", ".", "Go", "Done", "Delete"), from uiautomator. */
function keyboardKeys() {
  const keys = {};
  for (const n of uiNodes({ windows: true })) {
    if (!n.bounds || n.pkg === CHROME || !/inputmethod/.test(n.pkg)) continue;
    const label = n.desc || n.text;
    if (label && !(label in keys)) keys[label] = { x: Math.round((n.bounds[0] + n.bounds[2]) / 2), y: Math.round((n.bounds[1] + n.bounds[3]) / 2) };
  }
  return keys;
}

/** Chrome's "Save password?" bubble after the sign-in: swiped away (it covers the top of the page). */
async function dismissSavePassword() {
  for (let i = 0; i < 6; i++) {
    const bubble = uiNodes().find((n) => n.pkg === CHROME && n.bounds && /^Save password\?$/.test(n.text));
    if (!bubble) return;
    const [x1, y1, , y2] = bubble.bounds;
    const y = Math.round((y1 + y2) / 2);
    sh(`input swipe ${x1 + 40} ${y} ${x1 + 40} ${Math.max(0, y1 - 300)} 150`);
    await sleep(800);
  }
}

/** Taps Chrome's own prompts away (notifications, sign-in, tips) if any is on screen. */
async function dismissChromePrompts() {
  for (let i = 0; i < 4; i++) {
    const btn = uiNodes().find((n) => n.pkg === CHROME && n.bounds && /^(No thanks|Not now|Got it|Use without an account|No, thanks|Dismiss|Skip)$/i.test(n.text));
    if (!btn) return;
    const [x1, y1, x2, y2] = btn.bounds;
    sh(`input tap ${Math.round((x1 + x2) / 2)} ${Math.round((y1 + y2) / 2)}`);
    await sleep(800);
  }
}

/** Logs pointer, touch, click and key events (window, capture) with where they landed. */
function eventLog() {
  window.__ev = [];
  for (const t of ['pointerdown', 'pointerup', 'pointercancel', 'touchstart', 'touchend', 'click', 'dblclick', 'keydown']) {
    window.addEventListener(t, (e) => {
      const p = e.touches?.[0] ?? e.changedTouches?.[0] ?? e;
      const tg = e.target instanceof Element ? e.target : null;
      window.__ev.push({
        t, at: Math.round(e.timeStamp), type: e.pointerType || undefined, trusted: e.isTrusted, key: e.key,
        x: p.clientX, y: p.clientY, on: tg?.tagName, label: (tg?.getAttribute('aria-label') || tg?.textContent || '').trim().slice(0, 40),
      });
    }, { capture: true, passive: true });
  }
}
const takeEvents = (page) => page.evaluate(() => (window.__ev ? window.__ev.splice(0) : null));
const summarise = (list) => (list || []).map((e) => `${e.t}${e.type ? `(${e.type})` : ''}${e.key ? `[${e.key}]` : ''}@${e.on}`).join(' ');

/** The page's zoom and any page text selected (the price box selecting its own old price doesn't count). */
const view = (page) => page.evaluate(() => {
  const a = document.activeElement;
  const inField = !!a && (a.tagName === 'INPUT' || a.tagName === 'TEXTAREA');
  return { scale: window.visualViewport ? window.visualViewport.scale : 1, selected: inField ? '' : String(window.getSelection()), scrollY: Math.round(window.scrollY) };
});

/**
 * CSS px -> screen px. `off` is where the page's (0, 0) is on the screen: first from Chrome's toolbar
 * (uiautomator), then from where each tap actually landed (the logged clientX / clientY).
 */
const screen = { dpr: 1, off: { x: 0, y: 0 } };
function toScreen(p) {
  return { x: Math.round(screen.off.x + (p.x - p.vx) * screen.dpr), y: Math.round(screen.off.y + (p.y - p.vy) * screen.dpr) };
}
/** The element's centre in CSS px (layout viewport), and the visual viewport's offset (the keyboard can pan it). */
async function cssCenter(loc) {
  return loc.evaluate((el) => {
    const b = el.getBoundingClientRect();
    const vv = window.visualViewport;
    return { x: b.x + b.width / 2, y: b.y + b.height / 2, w: b.width, h: b.height, vx: vv ? vv.offsetLeft : 0, vy: vv ? vv.offsetTop : 0 };
  });
}
/** Re-reads the page's place on the screen from the touches just logged (trusted pointerdowns). */
function recalibrate(sent, c, evs) {
  const downs = (evs || []).filter((e) => e.t === 'pointerdown' && e.trusted && e.type === 'touch');
  if (!downs.length || !sent) return;
  const d = downs[downs.length - 1];
  screen.off = { x: sent.x - (d.x - c.vx) * screen.dpr, y: sent.y - (d.y - c.vy) * screen.dpr };
}

/** OS-level taps (Android's input system), `gapMs` apart, all in one adb shell so the gap holds. */
function osTaps(p, count = 1, gapMs = 100) {
  const one = `input motionevent DOWN ${p.x} ${p.y}; input motionevent UP ${p.x} ${p.y}`;
  const parts = [];
  for (let i = 0; i < count; i++) {
    if (i) parts.push(`sleep ${(gapMs / 1000).toFixed(3)}`);
    parts.push(one);
  }
  sh(parts.join('; '));
  return p;
}

/** Taps `loc` (count times), then returns the events and whether every touch landed on it. */
async function tapOn(page, loc, { count = 1, gapMs = 100, settle = 400 } = {}) {
  await loc.scrollIntoViewIfNeeded();
  await takeEvents(page);
  const c = await cssCenter(loc);
  const at = toScreen(c);
  const label = await loc.evaluate((el) => (el.getAttribute('aria-label') || el.textContent || '').trim().slice(0, 40));
  osTaps(at, count, gapMs);
  await sleep(settle);
  const evs = await takeEvents(page);
  recalibrate(at, c, evs);
  const downs = (evs || []).filter((e) => e.t === 'pointerdown');
  const onTarget = downs.length === count && downs.every((e) => e.trusted && e.type === 'touch'
    && Math.abs(e.x - c.x) <= c.w / 2 + 1 && Math.abs(e.y - c.y) <= c.h / 2 + 1);
  const gaps = downs.slice(1).map((e, i) => e.at - downs[i].at);
  return { evs, onTarget, gaps, css: { x: Math.round(c.x), y: Math.round(c.y) }, screen: at, label, landed: downs.map((e) => `${Math.round(e.x)},${Math.round(e.y)}@${e.label}`) };
}

const opened = (box, ms = 1500) => box.waitFor({ state: 'visible', timeout: ms }).then(() => true, () => false);
const cartRow = (page, name) => page.getByLabel(`Quantity for ${name}`).locator('xpath=../../..');
const priceText = (page, name) => cartRow(page, name).locator('div.text-\\[11px\\]').first().innerText().then((s) => s.trim());

/**
 * Signs in through the login page (setup, so Playwright fills it). The form is submitted with
 * requestSubmit: a CDP mouse click can miss "Sign in" while the keyboard slides up and pans the page.
 */
async function signInChrome(page, email, password) {
  for (let waited = 0; ; waited += 5000) {
    await page.goto(`${WEB}/login`);
    await page.locator('input[type="email"]').fill(email);
    await page.locator('input[type="password"]').fill(password);
    const reply = page.waitForResponse((r) => r.url().includes('/api/v1/auth/login'), { timeout: 20000 });
    reply.catch(() => {});
    await page.locator('form').filter({ has: page.locator('input[type="password"]') }).evaluate((f) => f.requestSubmit());
    const status = (await reply).status();
    if (status !== 429 || waited >= 75000) break;
    await sleep(5000);
  }
  await page.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 20000 });
}

/** Clean sign-in in Chrome as `who`, with the bill emptied, then `name` added to it by a tap. */
async function signedInWithLine(page, who, name, shotName) {
  await page.context().clearCookies();
  await page.goto(`${WEB}/login`);
  await page.evaluate(() => { localStorage.clear(); sessionStorage.clear(); });
  await signInChrome(page, who.email, who.password);
  await page.goto(`${WEB}/billing`);
  await sleep(1500);
  await dismissSavePassword();
  await page.evaluate(eventLog);
  const card = page.getByText(name, { exact: true }).first();
  await card.waitFor({ timeout: 20000 });
  screen.dpr = await page.evaluate(() => window.devicePixelRatio);
  const add = await tapOn(page, card, { settle: 800 });
  await page.getByLabel(`Quantity for ${name}`).waitFor({ timeout: 15000 });
  const file = screencap(shotName);
  return { add, file };
}

/** If the price box is still open (a step failed), a tap on `away` closes it, so the next step starts clean. */
async function closeEditor(page, box, away) {
  if (await box.count()) {
    await tapOn(page, away, { settle: 900 });
  }
}

/** Where the web page starts on the screen, from Chrome's toolbar (before any tap calibrates it). */
function initialOffset() {
  const nodes = uiNodes();
  const bar = nodes.find((n) => n.id === `${CHROME}:id/control_container`);
  const holder = nodes.find((n) => n.id === `${CHROME}:id/compositor_view_holder`);
  return { x: holder?.bounds?.[0] ?? 0, y: bar?.bounds?.[3] ?? holder?.bounds?.[1] ?? 0 };
}

await run(ID, async () => {
  const device = {
    serial: SERIAL,
    model: prop('ro.product.model'),
    android: prop('ro.build.version.release'),
    sdk: prop('ro.build.version.sdk'),
    chrome: (/versionName=(\S+)/.exec(sh(`dumpsys package ${CHROME}`)) || [])[1] ?? null,
    screen: sh('wm size').trim().replace(/^.*: /, ''),
    density: sh('wm density').trim().replace(/^.*: /, ''),
  };
  if (!device.chrome) throw new Error(`${BROWSER} (${CHROME}) isn't installed on ${SERIAL}: use a Google Play system image (or install it)`);

  // Seed: a firm, an Owner, a Cashier, one product at Rs 430.
  const f = await createFirm('c21b');
  const r = rand();
  const name = `Atta ${r}`;
  await createProduct(f.owner, name, 430, 50);
  const cashier = { email: `cashier-c21b-${r}@verify.test`, password: 'Cash-' + crypto.randomBytes(5).toString('hex') };
  await f.owner.post('/people', {
    name: `Cashier ${r}`, email: cashier.email, password: cashier.password, firms: [{ shopId: f.shopId, role: 'CASHIER' }],
  });
  await new Api(f.shopId).login(cashier.email, cashier.password);

  // Chrome: skip its first-run screens (read from the command-line file while it's the debug app),
  // reach Vite on the Mac's 127.0.0.1 (adb reverse), and open its DevTools socket to Playwright.
  sh(`am set-debug-app --persistent ${CHROME}`);
  sh(`echo "_ --disable-fre --no-default-browser-check --no-first-run" > /data/local/tmp/chrome-command-line`);
  try { sh(`pm grant ${CHROME} android.permission.POST_NOTIFICATIONS`); } catch { /* older Android */ }
  sh('settings put system screen_off_timeout 2147483647; svc power stayon true; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard');
  // Chrome and Chromium both open the DevTools socket "chrome_devtools_remote": only one may run.
  for (const pkg of new Set([CHROME, 'com.android.chrome', 'org.chromium.chrome'])) {
    try { sh(`am force-stop ${pkg}`); } catch { /* not installed */ }
  }
  adb('reverse', `tcp:${WEB_PORT}`, `tcp:${WEB_PORT}`);
  sh(`am start -a android.intent.action.VIEW -d ${WEB}/login ${CHROME}`);
  const cdpPort = Number(adb('forward', 'tcp:0', 'localabstract:chrome_devtools_remote').trim());
  let browser = null;
  let page = null;
  try {
    for (let i = 0; ; i++) {
      try {
        const v = await (await fetch(`http://127.0.0.1:${cdpPort}/json/version`)).json();
        device.chromeReported = v.Browser;
        break;
      } catch (err) {
        if (i > 30) throw new Error(`Chrome's DevTools socket didn't answer: ${err.message}`);
        await sleep(500);
      }
    }
    await sleep(2000);
    await dismissChromePrompts();
    browser = await chromium.connectOverCDP(`http://127.0.0.1:${cdpPort}`);
    const ctx = browser.contexts()[0];
    // The tab just opened on the app's address (the newest of them: earlier runs may have left some).
    page = ctx.pages().filter((p) => p.url().includes(`:${WEB_PORT}`)).pop() ?? null;
    if (!page) throw new Error(`No Chrome tab on ${WEB} (tabs: ${ctx.pages().map((p) => p.url()).join(', ')})`);
    await page.bringToFront();

    // ---- Owner ----
    await page.goto(`${WEB}/login`);
    await dismissChromePrompts();
    screen.off = initialOffset();
    const firstOffset = { ...screen.off };
    const owner = { email: f.email, password: f.password };
    const ownerSetup = await signedInWithLine(page, owner, name, '0-owner-line');
    if (!ownerSetup.add.onTarget) throw new Error(`The tap on the product card missed: ${JSON.stringify(ownerSetup.add)}`);
    const pageInfo = await page.evaluate(() => ({
      dpr: window.devicePixelRatio, innerWidth: window.innerWidth, innerHeight: window.innerHeight,
      viewport: document.querySelector('meta[name="viewport"]')?.content ?? null, ua: navigator.userAgent,
    }));
    const price = page.getByTitle(HINT);
    const box = page.getByLabel(`Price for ${name}`);
    await price.waitFor({ timeout: 10000 });
    const before = await priceText(page, name);

    // (a) Double-tap, 400, Enter.
    const aTap = await tapOn(page, price, { count: 2, gapMs: 100, settle: 200 });
    const aOpened = await opened(box);
    await sleep(900); // the keyboard slides up
    const aKeyboard = keyboard();
    const aView = await view(page);
    const aEditor = aOpened ? await box.evaluate((el) => ({
      focused: document.activeElement === el, inputMode: el.inputMode || el.getAttribute('inputmode'),
      value: el.value, allSelected: el.selectionStart === 0 && el.selectionEnd === el.value.length,
    })) : null;
    const aShot = screencap('a1-editor-keyboard');
    let aTyped = null;
    let aAfter = null;
    let aKeyboardAfter = null;
    let aKeys = null;
    if (aOpened) {
      await takeEvents(page);
      sh('input text 400');
      await sleep(400);
      aTyped = await box.inputValue().catch(() => null);
      screencap('a2-typed-400');
      sh('input keyevent 66');
      await sleep(900);
      aKeys = summarise((await takeEvents(page)).filter((e) => e.t === 'keydown'));
      aAfter = await priceText(page, name);
      aKeyboardAfter = keyboard();
    }
    const aView2 = await view(page);
    const aDone = screencap('a3-enter-kept-400');
    const aOk = aTap.onTarget && aTap.gaps[0] <= 300 && aOpened && !!aEditor?.focused && aEditor.inputMode === 'decimal'
      && aEditor.allSelected && aKeyboard.shown && /^number/.test(aKeyboard.kind || '')
      && aTyped === '400' && aAfter === 'Rs. 400.00 / PC' && aKeyboardAfter && !aKeyboardAfter.shown
      && aView.scale === 1 && aView.selected === '' && aView2.scale === 1;

    // (b) Double-tap, 410, a tap elsewhere: the bill's "Active Bill" heading. (A tap on the line's
    // name, right above the price box, is moved onto the box by Chrome's touch adjustment, as a
    // finger's would be, so "elsewhere" is somewhere with nothing tappable close by.)
    const away = page.getByText('Active Bill', { exact: true });
    await closeEditor(page, box, away);
    const bTap = await tapOn(page, price, { count: 2, gapMs: 100, settle: 200 });
    const bOpened = await opened(box);
    await sleep(900);
    const bKeyboard = keyboard();
    let bAfter = null;
    let bAway = null;
    let bKeyboardAfter = null;
    if (bOpened) {
      sh('input text 410');
      await sleep(400);
      screencap('b1-typed-410');
      bAway = await tapOn(page, away, { settle: 900 });
      bAfter = await priceText(page, name).catch(() => null);
      bKeyboardAfter = keyboard();
    }
    const bShot = screencap('b2-tap-away-kept-410');
    const bOk = bTap.onTarget && bTap.gaps[0] <= 300 && bOpened && bKeyboard.shown && bAfter === 'Rs. 410.00 / PC'
      && !!bAway?.onTarget && !!bKeyboardAfter && !bKeyboardAfter.shown;

    // (c) Double-tap, then 4, 2, 0 and the action key (Go / Done) tapped on Gboard's own keys:
    // the keyboard's own typing path (the IME commits the text), not key events.
    await closeEditor(page, box, away);
    const cTap = await tapOn(page, price, { count: 2, gapMs: 100, settle: 200 });
    const cOpened = await opened(box);
    await sleep(900);
    const cKeyboard = keyboard();
    let cKeysSeen = null;
    let cAction = null;
    let cTyped = null;
    let cAfter = null;
    let cEvents = null;
    let cKeyboardAfter = null;
    if (cOpened) {
      const keys = keyboardKeys();
      cKeysSeen = Object.keys(keys);
      cAction = ['Go', 'Done', 'Next', 'Enter'].find((k) => keys[k]) ?? null;
      if (['4', '2', '0'].every((k) => keys[k]) && cAction) {
        await takeEvents(page);
        for (const k of ['4', '2', '0']) {
          osTaps(keys[k]);
          await sleep(250);
        }
        await sleep(300);
        cTyped = await box.inputValue().catch(() => null);
        screencap('c1-gboard-typed-420');
        osTaps(keys[cAction]);
        await sleep(900);
        cEvents = summarise((await takeEvents(page)).filter((e) => e.t === 'keydown'));
        cAfter = await priceText(page, name).catch(() => null);
        cKeyboardAfter = keyboard();
      }
    }
    const cShot = screencap('c2-gboard-go-kept-420');
    const cOk = cTap.onTarget && cOpened && cKeyboard.shown && cTyped === '420' && cAfter === 'Rs. 420.00 / PC'
      && !!cKeyboardAfter && !cKeyboardAfter.shown;
    await closeEditor(page, box, away);

    // (d) One tap; two taps 700 ms apart; + and −.
    const dOne = await tapOn(page, price, { count: 1, settle: 100 });
    const oneTap = await opened(box, 800);
    const dSlow = await tapOn(page, price, { count: 2, gapMs: 700, settle: 100 });
    const slowTaps = await opened(box, 800);
    const dView = await view(page);
    const dKeyboard = keyboard();
    screencap('d1-single-and-slow-taps');
    const row = cartRow(page, name);
    const qty = page.getByLabel(`Quantity for ${name}`);
    const plus = await tapOn(page, row.locator('button').nth(1), { settle: 500 });
    const qtyPlus = await qty.inputValue();
    screencap('d2-plus-qty-2');
    const minus = await tapOn(page, row.locator('button').nth(0), { settle: 500 });
    const qtyMinus = await qty.inputValue();
    const dShot = screencap('d3-minus-qty-1');
    const dOk = dOne.onTarget && dSlow.onTarget && dSlow.gaps[0] >= 600 && !oneTap && !slowTaps && dView.scale === 1 && dView.selected === ''
      && !dKeyboard.shown && plus.onTarget && minus.onTarget && qtyPlus === '2' && qtyMinus === '1';

    // ---- (e) Cashier ----
    const cashierSetup = await signedInWithLine(page, cashier, name, 'e0-cashier-line');
    const cPrice = cartRow(page, name).getByText('Rs. 430.00 / PC');
    await cPrice.waitFor({ timeout: 10000 });
    const eTap = await tapOn(page, cPrice, { count: 2, gapMs: 100, settle: 200 });
    const eBoxes = await opened(page.getByLabel(`Price for ${name}`), 1200);
    const eHints = await page.getByTitle(HINT).count();
    const eView = await view(page);
    const eKeyboard = keyboard();
    const eStill = await cPrice.innerText().then((s) => s.trim());
    const eShot = screencap('e1-cashier-double-tap');
    const eOk = cashierSetup.add.onTarget && eTap.onTarget && eTap.gaps[0] <= 300 && !eBoxes && eHints === 0 && !eKeyboard.shown && eStill === 'Rs. 430.00 / PC';

    const out = {
      device, pageInfo, offset: { fromToolbar: firstOffset, fromTaps: { x: Math.round(screen.off.x), y: Math.round(screen.off.y) } },
      owner: { before, firstTap: ownerSetup.add },
      a: { ok: aOk, tap: aTap, opened: aOpened, nativeDblclick: aTap.evs?.some((e) => e.t === 'dblclick'), events: summarise(aTap.evs), editor: aEditor, keyboard: aKeyboard, view: aView, typed: aTyped, keys: aKeys, after: aAfter, keyboardAfter: aKeyboardAfter, viewAfter: aView2, shots: [aShot, aDone] },
      b: { ok: bOk, tap: bTap, opened: bOpened, keyboard: bKeyboard, away: bAway && { onTarget: bAway.onTarget, landed: bAway.landed }, after: bAfter, keyboardAfter: bKeyboardAfter, shot: bShot },
      c: { ok: cOk, tap: cTap, opened: cOpened, keyboard: cKeyboard, gboardKeys: cKeysSeen, actionKey: cAction, typed: cTyped, keydowns: cEvents, after: cAfter, keyboardAfter: cKeyboardAfter, shot: cShot },
      d: { ok: dOk, oneTap: { opened: oneTap, onTarget: dOne.onTarget }, slowTaps: { opened: slowTaps, gaps: dSlow.gaps, onTarget: dSlow.onTarget }, view: dView, keyboard: dKeyboard, qtyPlus, qtyMinus, shot: dShot },
      e: { ok: eOk, tap: eTap, opened: eBoxes, hints: eHints, view: eView, keyboard: eKeyboard, still: eStill, shot: eShot },
    };
    for (const k of ['a', 'b', 'c', 'd', 'e']) for (const t of [out[k].tap]) if (t) delete t.evs;
    const correct = aOk && bOk && cOk && dOk && eOk;
    const where = `${device.model}, Android ${device.android} (API ${device.sdk}), ${BROWSER} ${device.chrome}`;
    verdict(ID, correct,
      correct
        ? `On real ${BROWSER} for Android in the emulator (${where}), with OS-level touches: two taps ${aTap.gaps[0]} ms apart on the Owner's line price opened the price box (focused, old price selected, the on-screen keyboard up as ${aKeyboard.kind}, zoom 1, no text selected); 400 + Enter kept Rs 400 and closed the keyboard; 410 + a tap elsewhere kept Rs 410; 4, 2, 0 and Go tapped on Gboard's own keys kept Rs 420. One tap and two taps ${dSlow.gaps[0]} ms apart opened nothing; + and − made 2 then 1. A Cashier's two taps opened nothing.`
        : `Double-tapping a bill line's price on real ${BROWSER} for Android (${where}) did not behave as expected: ${['a', 'b', 'c', 'd', 'e'].filter((k) => !out[k].ok).join(', ')} failed.`,
      out);
  } finally {
    await page?.close().catch(() => {}); // its tab: runs don't pile tabs up
    await browser?.close().catch(() => {});
    try { adb('forward', '--remove', `tcp:${cdpPort}`); } catch { /* gone */ }
    try { adb('reverse', '--remove', `tcp:${WEB_PORT}`); } catch { /* gone */ }
    try { sh(`am clear-debug-app; rm -f /data/local/tmp/chrome-command-line /sdcard/c21b-ui.xml`); } catch { /* gone */ }
  }
});
