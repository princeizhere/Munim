// Runs every browser check in turn and prints PASS, FAIL or ERROR for each.
// Usage (from tests/e2e/, with the server on 8093 and Vite on 5193 already running):
//   node run-all.mjs            # all
//   node run-all.mjs b5-1 a3    # only scripts whose file name starts with these
//   node run-all.mjs astra      # only the 25 Oct Astra reviews' checks (astra/, astra2/, astra3/)
// Other ports: E2E_API_PORT=8094 E2E_WEB_PORT=5194 node run-all.mjs
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const DIR = path.dirname(new URL(import.meta.url).pathname);
// As in lib.mjs (not imported here: it needs run/secrets.json, which the server's first start writes).
const API = process.env.VERIFY_API || `http://127.0.0.1:${process.env.E2E_API_PORT || 8093}`;
const WEB = process.env.VERIFY_WEB || `http://127.0.0.1:${process.env.E2E_WEB_PORT || 5193}`;
// The 25 Oct Astra reviews' checks, in finding order: astra/as-<n>-*.mjs (round 1),
// astra2/r2-<n>-*.mjs (round 2) and astra3/s-<n>-*.mjs (security).
const reviewChecks = (folder, prefix) => fs.readdirSync(path.join(DIR, folder))
  .filter((f) => new RegExp(`^${prefix}-\\d+-.*\\.mjs$`).test(f))
  .sort((a, b) => parseInt(a.slice(prefix.length + 1), 10) - parseInt(b.slice(prefix.length + 1), 10))
  .map((f) => `${folder}/${f}`);
const ASTRA = [...reviewChecks('astra', 'as'), ...reviewChecks('astra2', 'r2'), ...reviewChecks('astra3', 's')];
const SCRIPTS = [
  'b5-1-voice-zero-price.mjs',
  'b5-2-voice-interim-overwrite.mjs',
  'b5-3-voice-session-guard.mjs',
  'b5-4-edit-credit-bill-cash.mjs',
  'b5-6-double-payment.mjs',
  'b5-8-inventory-500-cap.mjs',
  'b5-9-bills-1000-cap.mjs',
  'b4-1-settings-half-save.mjs',
  'a2-app-address-firm-menu.mjs',
  'a3-firm-param-login-next.mjs',
  'a4-sign-in-lands-in-firm.mjs',
  'a5-root-login-only.mjs',
  'c2-activity-log.mjs',
  'c3-whatsapp-bill.mjs',
  'c4-tally-busy-import.mjs',
  'c5-bill-price-for-customer.mjs',
  'c6-who-did-what-pages.mjs',
  'c7-import-dues-photo.mjs',
  'c8-blur-behind-modals.mjs',
  'c9-settings-owner-only.mjs',
  'c10-decimal-quantities.mjs',
  'c11-price-rule.mjs',
  'c12-correct-opening-dues.mjs',
  'c13-customer-bill-history.mjs',
  'c14-deleted-bills.mjs',
  'c15-bill-panel-only.mjs',
  'c16-payment-date.mjs',
  'c17-add-customer-from-billing.mjs',
  'c18-bill-units.mjs',
  'c21-price-double-tap-touch.mjs',
  'c22-whatsapp-cloud.mjs',
  'c31-paged-inventory-pickers-import.mjs',
  'c32-failure-states.mjs',
  'c34-signed-in-skips-landing.mjs',
  'c37-camera-photo.mjs',
  'c38-universal-import.mjs',
  'c39-bill-makes-new-products.mjs',
  'c40-pr55-features.mjs',
  'c42-bill-row-opens.mjs',
  'c44-receipt-qty-columns.mjs',
  'c45-open-box-keeps-boxes.mjs',
  'c46-supplier-companies.mjs',
  'c47-bill-line-choices.mjs',
  'c48-import-own-columns.mjs',
  'c49-own-columns-real-bills.mjs',
  'c50-big-units.mjs',
  'c51-iphone-home-screen.mjs',
  'c52-box-size-asked-once.mjs',
  'c53-customer-add-due.mjs',
  'c54-bill-panel-resize.mjs',
  'c55-logo-crop.mjs',
  'c56-sign-up.mjs',
  ...ASTRA,
  // Codex review of main (4 Nov 2026): each check reproduces one finding (FAIL = the bug is back).
  'cr-a5a-1-voice-edit-qty-placeholder.mjs',
  'cr-a5a-2-edit-bill-discount.mjs',
  'cr-a5a-3-photo-bill-blank-price.mjs',
  'cr-a5a-4-photo-bill-frozen-while-saving.mjs',
  'cr-a5a-5-photo-bill-merged-total.mjs',
  'cr-a5b-1-purchase-frozen-while-saving.mjs',
  'cr-a5b-3-warehouse-count-refresh.mjs',
  'cr-a6-1-two-tab-payments.mjs',
  'cr-a6-2-invoice-lines.mjs',
  'cr-a6-4-payment-close-while-saving.mjs',
  'cr-a6-5-retry-id-no-storage.mjs',
  'cr-a6-7-return-rounding.mjs',
  'cr-a6-8-activate-then-default.mjs',
  'cr-f4-2-return-precision.mjs',
  'cr-f4-4-inventory-stale-list.mjs',
  'cr-g4-1-inventory-total-after-warehouse-read.mjs',
  'cr-g4-3-return-large-amount.mjs',
];

async function up(url) {
  try {
    const r = await fetch(url);
    return r.status < 500;
  } catch {
    return false;
  }
}

if (!(await up(`${API}/api/v1/public/host`)) || !(await up(`${WEB}/`))) {
  console.error(`Server (${API}) or Vite (${WEB}) is not running. See README.md.`);
  process.exit(3);
}

const filters = process.argv.slice(2).map((s) => s.toLowerCase());
const chosen = SCRIPTS.filter((s) => filters.length === 0
  || filters.some((f) => s.startsWith(f) || path.basename(s).startsWith(f)));
// A filter that matches nothing in SCRIPTS (a check missing from the list, or a typo) says so, rather than running nothing quietly.
for (const f of filters) {
  if (!SCRIPTS.some((s) => s.startsWith(f) || path.basename(s).startsWith(f))) console.warn(`No check in run-all.mjs matches "${f}".`);
}
// C21 also runs on WebKit (Safari's engine), which `npx playwright install chromium` leaves out: install it once.
if (chosen.some((s) => s.startsWith('c21-'))) {
  const { webkit } = await import('playwright');
  if (!fs.existsSync(webkit.executablePath())) {
    console.log("Installing Playwright's WebKit for C21 (once) ...");
    spawnSync('npx', ['playwright', 'install', 'webkit'], { cwd: DIR, stdio: 'inherit' });
  }
}
const summary = [];
for (const script of chosen) {
  console.log(`\n=== ${script} ===`);
  const t0 = Date.now();
  const r = spawnSync(process.execPath, [path.join(DIR, script)], { cwd: DIR, stdio: 'inherit' });
  // b5-1-… → B5-1, as-7-… → AS-7, r2-4-… → R2-4; a2-app-… → A2, c1-catalogue-… → C1.
  // cr-a5a-1-… → CR-A5a-1 (the Codex-review checks).
  const [first, second, third] = path.basename(script).split('-');
  const id = first === 'cr'
    ? `CR-${second[0].toUpperCase()}${second.slice(1)}-${third}`
    : (/^\d+$/.test(second) ? `${first}-${second}` : first).toUpperCase();
  const file = path.join(DIR, 'results', `${id}.json`);
  const res = fs.existsSync(file) ? JSON.parse(fs.readFileSync(file, 'utf8')) : null;
  summary.push({ id, script, exit: r.status, verdict: res?.verdict ?? 'ERROR', secs: Math.round((Date.now() - t0) / 1000), evidence: res?.evidence ?? '' });
}

console.log('\n================ SUMMARY ================');
for (const s of summary) console.log(`${s.id.padEnd(5)} ${s.verdict.padEnd(6)} (exit ${s.exit}, ${s.secs}s)  ${s.script}\n      ${s.evidence}`);
fs.writeFileSync(path.join(DIR, 'results', 'summary.json'), JSON.stringify(summary, null, 2));
process.exitCode = summary.every((s) => s.verdict === 'PASS') ? 0 : 1;
