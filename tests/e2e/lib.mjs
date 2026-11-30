// Shared helpers for the browser checks (tests/e2e/*.mjs).
// API seeding goes straight to the throwaway server on 127.0.0.1:8093 (a FOREIGN host,
// where the admin API and the X-Shop-Id header work). The browser uses Vite on 5193.
// Other ports: E2E_API_PORT and E2E_WEB_PORT, as given to run/start-server.sh and run/start-vite.sh.
import { chromium } from 'playwright';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';

export const DIR = path.dirname(new URL(import.meta.url).pathname);
export const API_PORT = Number(process.env.E2E_API_PORT || 8093);
/** Vite's port: the app's addresses are `<name>.<BASE_DOMAIN>:<WEB_PORT>`. */
export const WEB_PORT = Number(process.env.E2E_WEB_PORT || 5193);
/**
 * The server's base domain, as given to run/start-server.sh: `localhost` by default (each address
 * signs in through the hand-over), or e.g. E2E_BASE_DOMAIN=lvh.me with E2E_COOKIE_DOMAIN=lvh.me
 * (one shared sign-in cookie, as in production).
 */
export const BASE_DOMAIN = process.env.E2E_BASE_DOMAIN || 'localhost';
/** One of the app's addresses on Vite: `http://<label>.<BASE_DOMAIN>:<WEB_PORT>`, or the base domain itself for null. */
export const hostOrigin = (label) => `http://${label ? label + '.' : ''}${BASE_DOMAIN}:${WEB_PORT}`;
/** The base address: the landing page, and the one sign-in for everyone at `/login` (since 31 Oct 2026). */
export const SIGN_IN_ORIGIN = hostOrigin(null);
/** The app's address: the firm chooser and Staff (its `/login` moves to SIGN_IN_ORIGIN's). */
export const APP_ORIGIN = hostOrigin('app');
export const API = process.env.VERIFY_API || `http://127.0.0.1:${API_PORT}`;
/** Single-host web origin (127.0.0.1 is a FOREIGN host for the server, so the app runs on one host). */
export const WEB = process.env.VERIFY_WEB || `http://127.0.0.1:${WEB_PORT}`;
export const SHOTS = path.join(DIR, 'shots');
export const RESULTS = path.join(DIR, 'results');
const SECRETS = JSON.parse(fs.readFileSync(path.join(DIR, 'run', 'secrets.json'), 'utf8'));
const PSQL = process.env.PSQL || 'psql';
export const DB = process.env.E2E_DB || 'munim_e2e';

fs.mkdirSync(SHOTS, { recursive: true });
fs.mkdirSync(RESULTS, { recursive: true });

export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
export const rand = () => crypto.randomBytes(3).toString('hex');

/** A tiny API client with its own cookie (the jwt session) and optional firm header. */
export class Api {
  constructor(shopId = null) {
    this.cookie = null;
    this.token = null;
    this.shopId = shopId;
  }

  async req(method, url, body, { headers = {}, okStatuses } = {}) {
    const h = { Accept: 'application/json', ...headers };
    if (body !== undefined) h['Content-Type'] = 'application/json';
    if (this.cookie) h.Cookie = this.cookie;
    if (this.shopId != null) h['X-Shop-Id'] = String(this.shopId);
    const res = await fetch(API + '/api/v1' + url, { method, headers: h, body: body === undefined ? undefined : JSON.stringify(body) });
    const setCookies = res.headers.getSetCookie ? res.headers.getSetCookie() : [];
    for (const c of setCookies) {
      const m = /^jwt=([^;]*)/.exec(c);
      if (m && m[1]) {
        this.token = m[1];
        this.cookie = `jwt=${m[1]}`;
      }
    }
    const text = await res.text();
    let data = null;
    try { data = text ? JSON.parse(text) : null; } catch { data = text; }
    const ok = okStatuses ? okStatuses.includes(res.status) : res.ok;
    if (!ok) throw new Error(`${method} ${url} -> ${res.status}: ${text.slice(0, 400)}`);
    return data;
  }

  get(url, opts) { return this.req('GET', url, undefined, opts); }
  post(url, body, opts) { return this.req('POST', url, body ?? {}, opts); }
  put(url, body, opts) { return this.req('PUT', url, body ?? {}, opts); }
  patch(url, body, opts) { return this.req('PATCH', url, body ?? {}, opts); }

  async login(email, password) {
    // The server allows 30 sign-ins a minute from one address, and every script signs in
    // from 127.0.0.1: over it (a full run), wait for the minute to pass instead of failing.
    for (let waited = 0; ; waited += 5000) {
      try {
        return await this.post('/auth/login', { email, password });
      } catch (err) {
        if (!/ -> 429:/.test(err.message) || waited >= 75000) throw err;
        await sleep(5000);
      }
    }
  }
}

/**
 * The owner chooses their password from their one-time link, as every owner does: nobody at Munim
 * sets it (owner, 20 Nov 2026). `link` is the onboarding answer's `loginLink` (or a set-up's answer).
 * The server allows 20 a minute from one address: over it, wait for the minute to pass.
 */
export async function choosePassword(link, password) {
  const token = link?.token;
  if (!token) throw new Error('No login link to choose a password with');
  for (let waited = 0; ; waited += 5000) {
    try {
      return await new Api().post('/auth/set-password', { token, password });
    } catch (err) {
      if (!/ -> 429:/.test(err.message) || waited >= 75000) throw err;
      await sleep(5000);
    }
  }
}

/** The admin onboards a new owner (`body` as the console sends it), who then chooses `password` from their link. */
/**
 * A fresh owner with one firm and its web address, made through sign-up (anyone, no approval) and
 * signed in through the API with X-Shop-Id set. Each script makes its own so the runs never share data.
 */
export async function createFirm(tag) {
  const r = rand();
  const email = `owner-${tag}-${r}@verify.test`;
  const password = 'Owner-' + crypto.randomBytes(6).toString('hex');
  const shopName = `Verify ${tag.toUpperCase()} ${r}`;
  const owner = new Api();
  const me = await owner.post('/auth/signup', { name: `Owner ${tag}`, email, password, shopName });
  owner.shopId = me.selectedFirm.id;
  return { owner, shopId: me.selectedFirm.id, subdomain: me.selectedFirm.subdomain, email, password, shopName, ownerId: me.id };
}

export async function createProduct(owner, name, sellingPrice, stockQuantity = 100, extra = {}) {
  return owner.post('/products', { name, sellingPrice, costPrice: Math.max(1, Math.round(sellingPrice * 0.8)), stockQuantity, lowStockThreshold: 5, unit: 'PC', ...extra });
}

/**
 * Since 13 Nov 2026 every product a products import or Update Inventory brings in needs an MRP. Types
 * `mrp` (or the row's cost, rounded up, when that is more) into each MRP box still empty: the import
 * review's (import-row-mrp-<row>) and the Update Inventory table's lines marked "MRP needed"
 * (inventory-line-mrp-<idx>); then the empty "Sale price needed" boxes (typeMissingSalePrices).
 * Returns how many MRPs it typed.
 */
export async function typeMissingMrps(scope, mrp = 999) {
  // The boxes' test ids first, then each box by its own id: filling one re-renders the table (an
  // Update Inventory box loses its "No MRP" title), so a list of nth() locators would shift under us.
  const ids = async (sel) => scope.locator(sel).evaluateAll((els) => els.map((e) => e.getAttribute('data-testid')));
  // Since 14 Nov 2026 the cost may not be above the MRP: a row costing more gets its cost (rounded up).
  const atLeastCost = async (box) => {
    const cost = box.locator('xpath=ancestor::tr[1]').locator('input[data-testid*="cost"]');
    if (!(await cost.count())) return mrp;
    const n = Number(String(await cost.first().inputValue()).replace(/,/g, ''));
    return Number.isFinite(n) && n > mrp ? Math.ceil(n) : mrp;
  };
  let typed = 0;
  for (const id of await ids('[data-testid^="import-row-mrp-"]')) {
    const box = scope.getByTestId(id);
    if (!(await box.inputValue())) { await box.fill(String(await atLeastCost(box))); typed++; }
  }
  for (const id of await ids('[data-testid^="inventory-line-mrp-"][title^="No MRP"]')) {
    const box = scope.getByTestId(id);
    if (await box.isEnabled() && !(await box.inputValue())) { await box.fill(String(await atLeastCost(box))); typed++; }
  }
  // Since 14 Nov 2026 a product needs a sale price too: typed after the MRPs, at or below them.
  await typeMissingSalePrices(scope);
  return typed;
}

/**
 * Since 14 Nov 2026 every product a products import or Update Inventory brings in needs a sale price,
 * never above its MRP (per piece: MRP × pack on a line billed in cases). Types one into each empty
 * "Sale price needed" box (data-needs="sale-price": import-row-sale_price-<row>, import-added-…,
 * inventory-line-sale-<idx>): the box's limit (data-max, MRP × pack), else `price`. Type the MRPs
 * first (typeMissingMrps does, then calls this). Returns how many it typed.
 */
export async function typeMissingSalePrices(scope, price = 99) {
  const ids = await scope.locator('[data-needs="sale-price"]').evaluateAll((els) => els.map((e) => e.getAttribute('data-testid')));
  let typed = 0;
  for (const id of ids) {
    const box = scope.getByTestId(id);
    if (!(await box.isEnabled()) || (await box.inputValue())) continue;
    const max = Number(await box.getAttribute('data-max'));
    await box.fill(String(max > 0 ? max : price));
    typed++;
  }
  return typed;
}

export async function createCustomer(owner, name, phone) {
  return owner.post('/customers', { name, phone: phone ?? ('9' + String(Math.floor(Math.random() * 1e9)).padStart(9, '0')), city: 'Indore' });
}

/** Runs async jobs with a small concurrency limit. */
export async function pool(items, limit, fn) {
  const out = new Array(items.length);
  let i = 0;
  const workers = Array.from({ length: limit }, async () => {
    while (i < items.length) {
      const idx = i++;
      out[idx] = await fn(items[idx], idx);
    }
  });
  await Promise.all(workers);
  return out;
}

/** psql against the verification database; returns trimmed stdout (tuples only, '|' separated). */
export function sql(query) {
  // Several servers and test runs share the local Postgres: when it's full for a moment, wait and try again (up to a minute).
  for (let tries = 0; ; tries++) {
    try {
      return execFileSync(PSQL, ['-h', 'localhost', '-U', 'postgres', '-d', DB, '-At', '-F', '|', '-c', query], {
        env: { ...process.env, PGPASSWORD: 'admin' }, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'],
      }).trim();
    } catch (err) {
      if (tries >= 30 || !/too many clients/.test(String(err.stderr ?? err.message))) throw err;
      execFileSync('sleep', ['2']);
    }
  }
}

/**
 * A firm changed straight in the database (a check moving its plan's end) announces nothing: tell
 * every server's access cache about it, as the app's own changes do (Postgres NOTIFY, AccessEvents).
 */
export function forgetAccess(shopId) {
  sql(`SELECT pg_notify('munim_access', 's:${shopId}')`);
}

/**
 * Chromium for a check. `pdfViewer`: the full Chromium (headless, its new mode) instead of the
 * headless shell, as it shows PDFs in the page as Chrome does (an A4 print, C15).
 */
export async function launch({ voice = false, pdfViewer = false } = {}) {
  const args = voice ? ['--use-fake-ui-for-media-stream', '--use-fake-device-for-media-stream'] : [];
  return chromium.launch({ headless: process.env.HEADED ? false : true, args, ...(pdfViewer ? { channel: 'chromium' } : {}) });
}

export async function newContext(browser, opts = {}) {
  const ctx = await browser.newContext({ timezoneId: 'Asia/Kolkata', locale: 'en-IN', viewport: { width: 1440, height: 900 }, ...opts });
  await muteHotUpdates(ctx);
  return ctx;
}

/**
 * Vite's hot updates, muted: each page keeps the client code it loaded. Another session editing the
 * client makes Vite update or reload every open page, which would cut a check off halfway (a request's
 * answer lost to a reload). Vite's socket is on the page's own address at `/?token=`; only its
 * "connected" and pings get through, and Vite restarting doesn't close it for the page. The app's own
 * sockets (/ws/...) are left alone.
 */
async function muteHotUpdates(ctx) {
  await ctx.routeWebSocket(/^wss?:\/\/[^/]+\/\?token=/, (ws) => {
    const server = ws.connectToServer();
    ws.onMessage((m) => server.send(m));
    server.onMessage((m) => {
      let type = null;
      try { type = JSON.parse(String(m)).type; } catch { /* not Vite's JSON */ }
      if (type === 'connected' || type === 'ping' || type === 'pong') ws.send(m);
    });
    // Vite restarting closes its side: the page's stays open, or Vite's client would reload the page once it's back.
    server.onClose(() => {});
  });
}

/**
 * Signs in through the real login page on `origin` and waits until the app has left /login.
 * Like Api.login: over the server's 30 sign-ins a minute from one address (a full run), it
 * waits for the minute to pass and tries again instead of failing.
 */
export async function signIn(page, email, password, origin = WEB) {
  for (let waited = 0; ; waited += 5000) {
    await page.goto(origin + '/login');
    await page.locator('input[type="email"]').fill(email);
    await page.locator('input[type="password"]').fill(password);
    const reply = page.waitForResponse((r) => r.url().includes('/api/v1/auth/login'), { timeout: 20000 });
    await page.locator('button[type="submit"]').click();
    const status = (await reply).status();
    if (status !== 429 || waited >= 75000) break;
    await sleep(5000);
  }
  await page.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 20000 });
}

/**
 * Records every address a page of `ctx` showed a sign-in form on (a password field), as the pages
 * render. Returns the list, filled as it goes.
 */
export async function watchSignInForms(ctx) {
  const seen = [];
  await ctx.exposeFunction('__signInFormSeen', (href) => { seen.push(href); });
  await ctx.addInitScript(() => {
    let reported = false;
    new MutationObserver(() => {
      if (!reported && document.querySelector('input[type="password"]')) {
        reported = true;
        try { window.__signInFormSeen(location.href); } catch { /* binding not there yet */ }
      }
    }).observe(document, { childList: true, subtree: true });
  });
  return seen;
}

export async function shot(page, name) {
  const file = path.join(SHOTS, name + '.png');
  await page.screenshot({ path: file, fullPage: false });
  return file;
}

/**
 * Records a verdict. `correct` = the page behaved correctly (the assertion passed).
 *   correct === true  -> PASS  (exit 0; for a review finding: a false positive)
 *   correct === false -> FAIL  (exit 1, the bug shows the way the finding predicts: a true positive)
 *   correct === null  -> ERROR (exit 2, the scenario couldn't be completed)
 *   correct === null  -> NOT REPRODUCED (exit 2)
 */
export function verdict(id, correct, evidence, details = {}) {
  const v = correct === true ? 'PASS' : correct === false ? 'FAIL' : 'ERROR';
  const out = { id, verdict: v, evidence, details, at: new Date().toISOString() };
  fs.writeFileSync(path.join(RESULTS, id + '.json'), JSON.stringify(out, null, 2));
  console.log(`\n[${id}] ${v}\n  ${evidence}`);
  if (Object.keys(details).length) console.log('  details:', JSON.stringify(details, null, 2).split('\n').join('\n  '));
  process.exitCode = correct === true ? 0 : correct === false ? 1 : 2;
  return out;
}

/** Wraps a script body: setup errors are reported as NOT REPRODUCED with the error. */
export async function run(id, body) {
  try {
    await body();
  } catch (err) {
    console.error(err);
    verdict(id, null, `Could not complete the scenario: ${err.message.split('\n')[0]}`);
  }
}

/** Value of a <input> */
export const inputValue = (loc) => loc.inputValue();

/**
 * Mocks the voice WebSocket (/ws/voice) in the page. Nothing reaches the real server: each
 * socket the page opens is recorded, answered with {type:'connected'} like VoiceStreamHandler,
 * and the test pushes interim_result / result messages itself (same shapes as the server:
 * {type, text, products: VoiceCommandResponse[]}).
 */
export async function mockVoice(page) {
  const sockets = [];
  await page.routeWebSocket(/\/ws\/voice/, (ws) => {
    const entry = { ws, url: ws.url(), closed: false, closedBy: null, audioFrames: 0, flushes: 0, openedAt: Date.now() };
    sockets.push(entry);
    ws.onMessage((m) => {
      try {
        const j = JSON.parse(m);
        if (j.type === 'flush') entry.flushes++;
        else if (j.audio) entry.audioFrames++;
      } catch { /* ignore */ }
    });
    ws.onClose((code, reason) => {
      entry.closed = true;
      entry.closedBy = 'page';
      entry.closeInfo = { code, reason, at: Date.now() };
      // Finish the closing handshake as the real server does, so the page gets its close event.
      ws.close({ code, reason }).catch(() => {});
    });
    ws.send(JSON.stringify({ type: 'connected' }));
  });
  return {
    sockets,
    open: () => sockets.filter((s) => !s.closed),
    send(entry, msg) {
      if (!entry.closed) entry.ws.send(JSON.stringify(msg));
    },
  };
}

/** A matched voice command as CommandParserService returns it (VoiceCommandResponse). */
export function voiceItem(product, { quantity = 1, price = null, action = 'ADD', spoken } = {}) {
  return {
    action,
    productName: spoken ?? product.name.toLowerCase(),
    productId: product.id,
    matchedName: product.name,
    quantity,
    price,
    originalText: spoken ?? product.name.toLowerCase(),
    matched: true,
    message: `${action} ${quantity} x ${product.name}`,
  };
}

/** Waits until fn() is truthy (polling), or throws after timeout. */
export async function until(fn, timeout = 10000, label = 'condition') {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    const v = await fn();
    if (v) return v;
    await sleep(50);
  }
  throw new Error(`Timed out waiting for ${label}`);
}

/**
 * Billing page (since PR #55, 11 Nov 2026): the payment tabs, Received, extra charges, Remind me and
 * Save Bill sit in a sheet that the bar's "Payment ›" button opens. Opens it (if it isn't open yet)
 * and returns it. `scope` is the page, or the part of it holding the bill (e.g. a phone's sheet).
 */
export async function openPayment(scope, timeout = 15000) {
  const sheet = scope.getByTestId('billing-payment-sheet');
  if (await sheet.isVisible().catch(() => false)) return sheet;
  await scope.getByTestId('billing-payment').click({ timeout });
  await sheet.waitFor({ timeout });
  return sheet;
}

/**
 * Bulk Import (every list page's import button, e.g. Inventory's Update Inventory): since 11 Nov 2026 the
 * button opens a sheet first, and a file is taken only while it's open. Opens the sheet (if it isn't
 * open), sets `files` on the import's file input and, for photos (gathered to be read together),
 * presses Read photos.
 */
export async function chooseImportFiles(page, files) {
  const input = page.locator('input[type="file"][accept*=".xml"]').first();
  await input.waitFor({ state: 'attached', timeout: 20000 });
  const sheet = page.getByTestId('bulk-import-sheet');
  if (!(await sheet.isVisible().catch(() => false))) {
    await input.locator('xpath=following-sibling::button[1]').click({ timeout: 20000 });
    await sheet.waitFor({ timeout: 10000 });
  }
  await input.setInputFiles(files);
  const read = sheet.getByTestId('bulk-import-read');
  if (await read.isVisible().catch(() => false)) await read.click({ timeout: 10000 });
}
