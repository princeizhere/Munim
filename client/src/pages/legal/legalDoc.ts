/**
 * The policy pages a payment gateway (Cashfree, Munim's) looks for when it checks the website:
 * Pricing, Terms, Privacy, Refunds, Delivery and Contact. Each page's words are in a file of their
 * own (terms.ts …), shown in the app by LegalPage, and also built into a page file of their own
 * (dist/terms.html, vite.config.ts) that the edge serves at /terms, readable without JavaScript.
 * Both use the markup and styles made here, so this file and the words use no React and no browser APIs.
 */

/** One paragraph or list item: plain text, with `[label](/path)` links and `**bold**` words. */
type Text = string;

/** A paragraph, a bulleted list, or a price shown large. */
export type Block = Text | Text[] | { price: string; per: string };

export interface LegalDoc {
  /** Its address, `/terms`; the page file is `terms.html`. */
  path: string;
  /** The small line above the heading. */
  kicker: string;
  title: string;
  /** For search results and link previews. */
  description: string;
  intro: Block[];
  sections: { heading: string; body: Block[] }[];
}

const LAST_UPDATED = '1 November 2026';

/** Who runs Munim and how to reach them; also the Grievance Officer. */
export const OPERATOR = {
  name: 'Lakshya Bagani',
  email: 'lakshyabagani123@gmail.com',
  phone: '+91 78982 29856',
  phoneHref: 'tel:+917898229856',
  whatsappHref: 'https://wa.me/917898229856',
  address: 'Bengaluru, Karnataka, India',
};

/** Every policy page, as the side list and the footer list them. */
const LEGAL_LINKS: [path: string, label: string][] = [
  ['/pricing', 'Pricing'],
  ['/terms', 'Terms of Service'],
  ['/privacy', 'Privacy Policy'],
  ['/refund-policy', 'Refund and Cancellation'],
  ['/shipping-policy', 'Shipping and Delivery'],
  ['/contact', 'Contact us'],
];

/** The landing page's sections, as its bar lists them (LandingPage.tsx). */
const LANDING_LINKS: [href: string, label: string][] = [
  ['/#how', 'How it works'],
  ['/#devices', 'Devices'],
  ['/#features', 'Features'],
  ['/#pricing', 'Pricing'],
  ['/#faq', 'FAQ'],
];

/** Lucide's phone-call, as the landing page's Contact us shows it. */
const PHONE_ICON = '<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" '
  + 'stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M13 2a9 9 0 0 1 9 9"/><path d="M13 6a5 5 0 0 1 5 5"/>'
  + '<path d="M13.832 16.568a1 1 0 0 0 1.213-.303l.355-.465A2 2 0 0 1 17 15h3a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2A18 18 0 0 1 2 4a2 2 0 0 1 2-2h3a2 2 0 0 1 '
  + '2 2v3a2 2 0 0 1-.8 1.6l-.468.351a1 1 0 0 0-.292 1.233 14 14 0 0 0 6.392 6.384"/></svg>';

const BRAND = '<a class="lg-brand" href="/"><span class="lg-brand-mark" aria-hidden="true"></span><span class="lg-brand-name">MUNIM</span></a>';

/** The browser tab's title. */
export const legalTitle = (doc: LegalDoc) => `${doc.title} | Munim`;

const ESCAPES: Record<string, string> = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };

export function escapeHtml(text: string): string {
  return text.replace(/[&<>"']/g, (c) => ESCAPES[c]);
}

/** Escaped first, so only these two marks ever become tags. */
function inline(text: Text): string {
  return escapeHtml(text)
    .replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (_, label: string, href: string) => `<a href="${href}">${label}</a>`)
    .replace(/\*\*([^*]+)\*\*/g, (_, words: string) => `<strong>${words}</strong>`);
}

function block(b: Block): string {
  if (typeof b === 'string') return `<p>${inline(b)}</p>`;
  if (Array.isArray(b)) return `<ul>${b.map((item) => `<li>${inline(item)}</li>`).join('')}</ul>`;
  return `<p class="lg-price"><b>${escapeHtml(b.price)}</b><span>${escapeHtml(b.per)}</span></p>`;
}

const links = (list: [href: string, label: string][]) => list.map(([href, label]) => `<li><a href="${href}">${escapeHtml(label)}</a></li>`).join('');

/** The landing page's footer: the brand, its sections, getting started, and every policy page. */
function footerHtml(): string {
  return `<footer class="lg-footer"><div class="lg-wrap lg-footer-inner">`
    + `<div class="lg-footer-brand">${BRAND}<p>Voice billing, order book and credit ledger for wholesale traders.</p></div>`
    + `<nav class="lg-footer-col" aria-label="Product"><p class="lg-footer-head">Product</p><ul>`
    + links([...LANDING_LINKS.slice(0, 3), ['/pricing', 'Pricing']]) + `</ul></nav>`
    + `<nav class="lg-footer-col" aria-label="Get started"><p class="lg-footer-head">Get started</p><ul>`
    + `<li><a class="lg-footer-cta" href="/#contact">${PHONE_ICON} Contact us</a></li>`
    + links([['/login', 'Log in'], ['/#faq', 'FAQ']]) + `</ul></nav>`
    + `<nav class="lg-footer-col" aria-label="Policies"><p class="lg-footer-head">Policies</p><ul>`
    + links(LEGAL_LINKS.slice(1)) + `</ul></nav>`
    + `</div><div class="lg-wrap lg-footer-base">`
    + `<span>© ${new Date().getFullYear()} Munim · ${escapeHtml(OPERATOR.name)}, ${escapeHtml(OPERATOR.address)}</span>`
    + `<span>Made for India’s wholesale traders</span>`
    + `</div></footer>`;
}

/**
 * The whole page, in the landing page's look: its bar, a short hero (its lined backdrop, the kicker
 * as its pill, the title), then the words in a card with "On this page" and the other policies beside
 * them (wide screens), and its footer.
 */
export function legalPageHtml(doc: LegalDoc): string {
  const contents = doc.sections.map((s, i) => `<li><a href="#s-${i + 1}">${escapeHtml(s.heading)}</a></li>`).join('');
  const policies = LEGAL_LINKS.map(([path, label]) =>
    `<li><a href="${path}"${path === doc.path ? ' aria-current="page"' : ''}>${escapeHtml(label)}</a></li>`).join('');
  return `<div class="lg-root">`
    + `<a class="lg-skip" href="#lg-main">Skip to content</a>`
    + `<header class="lg-nav"><div class="lg-wrap lg-nav-inner">${BRAND}`
    + `<nav class="lg-nav-links" aria-label="Sections">${LANDING_LINKS.map(([href, label]) => `<a href="${href}">${escapeHtml(label)}</a>`).join('')}</nav>`
    + `<div class="lg-nav-cta"><a class="lg-link-quiet" href="/login">Log in</a><a class="lg-btn" href="/#contact">${PHONE_ICON} Contact us</a></div>`
    + `</div></header>`
    + `<section class="lg-hero"><div class="lg-hero-bg" aria-hidden="true"></div><div class="lg-wrap lg-hero-inner">`
    + `<span class="lg-eyebrow"><span class="lg-eyebrow-dot"></span>${escapeHtml(doc.kicker)}</span>`
    + `<h1>${escapeHtml(doc.title)}</h1>`
    + `<p class="lg-lede">${escapeHtml(doc.description)}</p>`
    + `<p class="lg-updated">Last updated: ${LAST_UPDATED}</p>`
    + `</div></section>`
    + `<main id="lg-main" class="lg-wrap lg-body">`
    + `<aside class="lg-side">`
    + (contents ? `<nav aria-label="On this page"><p class="lg-side-head">On this page</p><ol class="lg-side-list">${contents}</ol></nav>` : '')
    + `<nav aria-label="Policies"><p class="lg-side-head">Policies</p><ul class="lg-side-list">${policies}</ul></nav>`
    + `</aside>`
    + `<article class="lg-doc">`
    + (doc.intro.length ? `<div class="lg-intro">${doc.intro.map(block).join('')}</div>` : '')
    + doc.sections.map((s, i) => `<section id="s-${i + 1}"><h2><span class="lg-num">${String(i + 1).padStart(2, '0')}</span>`
      + `${escapeHtml(s.heading)}</h2>${s.body.map(block).join('')}</section>`).join('')
    + `</article></main>`
    + footerHtml()
    + `</div>`;
}

/** The landing page's look (LandingPage.tsx: its bar, hero, buttons and footer), on the app's tokens (index.css). */
export const LEGAL_CSS = `
html, body{ height:auto !important; overflow:visible !important; overscroll-behavior:auto !important; }
.lg-root{ --lg-primary:#bd5733; --lg-primary-hover:#a94a29; --lg-accent-ink:oklch(54% 0.15 45); min-height:100vh; display:flex; flex-direction:column; background:var(--bg); color:var(--ink); font-family:'Inter', system-ui, -apple-system, 'Segoe UI', sans-serif; font-size:16px; line-height:1.65; -webkit-font-smoothing:antialiased; overflow-x:clip; overflow-wrap:break-word; }
.lg-root *{ box-sizing:border-box; }
.lg-root a{ color:inherit; text-decoration:none; }
.lg-root :focus-visible{ outline:3px solid var(--accent); outline-offset:3px; border-radius:6px; }
.lg-wrap{ width:100%; max-width:1280px; margin:0 auto; padding-left:max(24px, env(safe-area-inset-left, 0px)); padding-right:max(24px, env(safe-area-inset-right, 0px)); }
.lg-skip{ position:absolute; left:-9999px; top:8px; z-index:100; background:var(--ink); color:#fff !important; padding:8px 14px; border-radius:8px; }
.lg-skip:focus{ left:12px; }

.lg-nav{ position:sticky; top:0; z-index:40; background:oklch(98.5% 0.006 75 / .94); border-bottom:1px solid var(--line); backdrop-filter:saturate(1.3) blur(10px); }
.lg-nav-inner{ display:flex; align-items:center; gap:32px; height:72px; }
.lg-brand{ display:inline-flex; align-items:center; gap:11px; }
.lg-brand-mark{ width:32px; height:32px; flex-shrink:0; background:url('/tile-small.svg') center / 100% 100% no-repeat; }
.lg-brand-name{ font-weight:800; font-size:17px; letter-spacing:-0.01em; color:var(--ink); }
.lg-nav-links{ display:flex; gap:28px; }
.lg-nav-links a{ font-size:15px; font-weight:500; color:var(--ink-2); transition:color .15s; }
.lg-nav-links a:hover{ color:var(--ink); }
.lg-nav-cta{ margin-left:auto; display:flex; align-items:center; gap:18px; }
.lg-root a.lg-link-quiet{ font-size:15px; font-weight:600; color:var(--ink-2); }
.lg-root a.lg-link-quiet:hover{ color:var(--ink); }
.lg-root a.lg-btn{ display:inline-flex; align-items:center; gap:8px; padding:10px 15px; border-radius:var(--r-md, 12px); background:var(--lg-primary); color:#fff; font-weight:600; font-size:14px; line-height:1; white-space:nowrap; box-shadow:0 10px 24px -12px oklch(55% 0.15 40 / .7); transition:background .15s; }
.lg-root a.lg-btn:hover{ background:var(--lg-primary-hover); }

.lg-hero{ position:relative; overflow:hidden; padding:72px 0 60px; border-bottom:1px solid var(--line); }
.lg-hero-bg{ position:absolute; inset:0; pointer-events:none;
  background:
    radial-gradient(40% 75% at 82% 20%, oklch(93% 0.05 60 / .9), transparent 70%),
    repeating-linear-gradient(180deg, transparent 0 43px, var(--line) 43px 44px);
  -webkit-mask-image:linear-gradient(180deg, #000 0%, #000 55%, transparent 100%);
  mask-image:linear-gradient(180deg, #000 0%, #000 55%, transparent 100%);
}
.lg-hero-inner{ position:relative; display:grid; justify-items:start; }
.lg-eyebrow{ display:inline-flex; align-items:center; gap:10px; font-size:14px; font-weight:600; color:var(--ink-2); background:var(--surface); border:1px solid var(--line-2); padding:8px 16px 8px 12px; border-radius:999px; box-shadow:var(--shadow-1); }
.lg-eyebrow-dot{ width:8px; height:8px; border-radius:50%; background:var(--accent); box-shadow:0 0 0 4px oklch(70% 0.17 55 / .2); }
.lg-hero h1{ margin:22px 0 0; font-size:clamp(2.4rem, 5vw, 3.9rem); line-height:1; font-weight:800; letter-spacing:-0.045em; color:var(--ink); text-wrap:balance; padding-bottom:.06em; }
.lg-lede{ margin:18px 0 0; max-width:38em; font-size:clamp(1.05rem, 1.4vw, 1.2rem); line-height:1.6; color:var(--ink-2); }
.lg-updated{ margin:20px 0 0; font-size:13.5px; font-weight:500; color:var(--ink-3); }

.lg-body{ flex:1; display:grid; grid-template-columns:240px minmax(0, 1fr); gap:48px; align-items:start; padding-top:48px; padding-bottom:96px; }
.lg-side{ position:sticky; top:96px; display:grid; gap:28px; }
.lg-side-head{ margin:0 0 10px; padding-left:12px; font-size:12px; font-weight:700; letter-spacing:.09em; text-transform:uppercase; color:var(--ink-3); }
.lg-side-list{ list-style:none; margin:0; padding:0; display:grid; gap:2px; }
.lg-side-list a{ display:block; padding:7px 12px; border-radius:10px; font-size:14px; line-height:1.4; color:var(--ink-2); transition:background .15s, color .15s; }
.lg-side-list a:hover{ background:var(--surface); color:var(--ink); }
.lg-side-list a[aria-current]{ background:var(--surface); color:var(--ink); font-weight:600; box-shadow:inset 3px 0 0 var(--lg-primary), var(--shadow-1); }

.lg-doc{ max-width:860px; background:var(--surface); border:1px solid var(--line); border-radius:20px; box-shadow:var(--shadow-1); padding:44px 52px 52px; }
.lg-intro{ padding-bottom:32px; margin-bottom:32px; border-bottom:1px solid var(--line); }
.lg-intro p{ color:var(--ink); font-size:17px; }
.lg-doc > :first-child > :first-child{ margin-top:0; }
.lg-doc section{ scroll-margin-top:96px; }
.lg-doc section + section{ margin-top:32px; padding-top:32px; border-top:1px solid var(--line); }
.lg-doc h2{ margin:0; display:flex; align-items:baseline; gap:12px; font-size:1.3rem; line-height:1.3; font-weight:800; letter-spacing:-0.02em; color:var(--ink); }
.lg-num{ flex-shrink:0; font-size:13px; font-weight:700; letter-spacing:.02em; color:var(--lg-accent-ink); font-variant-numeric:tabular-nums; }
.lg-doc p, .lg-doc ul{ margin:14px 0 0; color:var(--ink-2); }
.lg-doc ul{ list-style:none; padding:0; display:grid; gap:8px; }
.lg-doc li{ position:relative; padding-left:22px; }
.lg-doc li::before{ content:''; position:absolute; left:5px; top:.68em; width:6px; height:6px; border-radius:50%; background:var(--accent); }
.lg-doc strong{ color:var(--ink); font-weight:650; }
.lg-doc a{ color:var(--lg-primary); text-decoration:underline; text-underline-offset:2px; }
.lg-doc a:hover{ color:var(--lg-primary-hover); }
.lg-doc .lg-price{ display:flex; flex-wrap:wrap; align-items:baseline; gap:4px 10px; margin-top:18px; padding:20px 24px; border-radius:16px; background:oklch(96.5% 0.025 60); border:1px solid oklch(90% 0.05 55); }
.lg-price b{ color:var(--ink); font-size:clamp(2.4rem, 5vw, 3rem); font-weight:800; line-height:1; letter-spacing:-0.04em; font-variant-numeric:tabular-nums; }
.lg-price span{ color:var(--ink-2); font-size:1.05rem; font-weight:500; }

.lg-footer{ padding:56px 0 calc(32px + env(safe-area-inset-bottom, 0px)); border-top:1px solid var(--line); background:var(--bg); }
.lg-footer-inner{ display:grid; grid-template-columns:minmax(0, 1.8fr) repeat(3, minmax(0, 1fr)); gap:40px 56px; align-items:start; }
.lg-footer-brand p{ margin:14px 0 0; color:var(--ink-2); font-size:15px; line-height:1.55; max-width:22em; }
.lg-footer-head{ margin:4px 0 16px; font-size:12px; font-weight:700; letter-spacing:.09em; text-transform:uppercase; color:var(--ink-3); }
.lg-footer-col ul{ list-style:none; padding:0; margin:0; display:grid; gap:12px; }
.lg-footer-col a{ color:var(--ink-2); font-size:15px; transition:color .15s; }
.lg-footer-col a:hover{ color:var(--ink); }
.lg-root .lg-footer-col a.lg-footer-cta{ display:inline-flex; align-items:center; gap:8px; font-weight:600; color:var(--lg-primary); }
.lg-root .lg-footer-col a.lg-footer-cta:hover{ color:var(--lg-primary-hover); }
.lg-footer-base{ margin-top:48px; display:flex; flex-wrap:wrap; justify-content:space-between; gap:8px 24px; font-size:14px; color:var(--ink-3); }
.lg-footer-base::before{ content:''; flex:0 0 100%; border-top:1px solid var(--line); margin-bottom:14px; }

@media (max-width: 1024px){
  .lg-nav-links{ display:none; }
  .lg-body{ grid-template-columns:minmax(0, 1fr); gap:0; padding-top:32px; padding-bottom:64px; }
  .lg-side{ display:none; }
  .lg-doc{ max-width:none; }
  .lg-footer-inner{ grid-template-columns:repeat(2, minmax(0, 1fr)); gap:32px 24px; }
  .lg-footer-brand{ grid-column:1 / -1; }
}
@media (max-width: 640px){
  .lg-nav-inner{ height:64px; gap:16px; }
  .lg-nav-cta{ gap:14px; }
  .lg-hero{ padding:44px 0 36px; }
  .lg-doc{ padding:28px 22px 32px; border-radius:16px; }
  .lg-intro{ padding-bottom:24px; margin-bottom:24px; }
  .lg-intro p{ font-size:16px; }
  .lg-doc section + section{ margin-top:24px; padding-top:24px; }
  .lg-doc h2{ font-size:1.15rem; }
}
@media (prefers-reduced-motion: reduce){
  .lg-root *{ transition:none !important; }
}
`;
