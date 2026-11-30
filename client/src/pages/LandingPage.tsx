import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { ComponentType, ReactNode } from 'react';
import { Link } from 'react-router-dom';
import HostLink from '../components/HostLink';
import {
  ArrowRight,
  Boxes,
  Camera,
  Check,
  ChevronDown,
  ClipboardList,
  Menu,
  Mic,
  UserPlus,
  Search,
  ShieldCheck,
  Smartphone,
  Users,
  Wallet,
  X,
} from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { firstAccessiblePath } from '../lib/permissions';
import { appUrl, isMultiHost, signInUrl } from '../lib/hosts';

/* ────────────────────────────────────────────────────────────────────────────
   Landing page — the public front door.

   Uses the app's own design tokens from index.css (--bg, --ink, --surface,
   --accent, --color-primary …) so it looks like the product it sells, and is
   built around real screenshots of the app (client/public/landing/*.webp,
   captured with demo wholesale data). One action for new visitors: the
   Contact us form at the bottom (there's no self sign-up — we call back and
   set up their account). All styles are scoped under `.lp-root`; the page
   scrolls with the window (see index.css).
   ──────────────────────────────────────────────────────────────────────────── */

const IMG = '/landing';

/** The order the hero's voice card "hears" — matches the cart in app-billing.webp. */
const HERO_WORDS = 'Sharma Kirana: ten bags of sugar, five cases of Parle-G, on credit'.split(' ');

interface DayStep {
  time: string;
  title: string;
  body: string;
  img: string;
  alt: string;
}

const DAY: DayStep[] = [
  {
    time: '5:00 PM',
    title: 'Bills without typing',
    body: 'Pick the customer and just say the items. Quantities, units and rates land in the bill, stock goes down, and the bill is ready to share on WhatsApp.',
    img: 'app-billing.webp',
    alt: 'Billing screen with a wholesale cart for Sharma Kirana Store',
  },
  {
    time: '8:30 PM',
    title: 'Every credit balance, settled',
    body: 'Each customer’s balance updates with every bill and payment. See who owes what, record a payment, and close the day knowing your numbers.',
    img: 'app-khata.webp',
    alt: 'Customer ledger showing balances for six retailers',
  },
];

interface Feature {
  icon: ComponentType<{ size?: number }>;
  title: string;
  body: string;
}

const FEATURES: Feature[] = [
  { icon: Mic, title: 'Voice billing', body: 'Speak in Hindi, English or a mix of both. Local product names and units like bags, boxes and cases are understood.' },
  { icon: ClipboardList, title: 'Bills from supplier photos', body: 'Photograph a supplier’s bill: Munim reads the lines, matches them to your products and adds the stock.' },
  { icon: Wallet, title: 'Customer ledger', body: 'Balances for every retailer, payments against bills, and a bill you can share on WhatsApp in one tap.' },
  { icon: Boxes, title: 'Stock that keeps itself', body: 'Every bill reduces stock. A low-stock list tells you what to reorder.' },
  { icon: Camera, title: 'Photo to bill', body: 'Photograph a handwritten bill and Munim reads the items into a digital bill.' },
  { icon: ShieldCheck, title: 'Staff & roles', body: 'Managers, salesmen and accountants each get their own login and see only their work.' },
];


const FAQ: { q: string; a: string }[] = [
  { q: 'How many phones can I use?', a: 'As many as you need: every phone, tablet and computer in your business, for you and all your staff. Add a new salesman or a new phone any time, and they see the same bills and stock straight away.' },
  { q: 'Will it understand the way I speak?', a: 'Yes. Speak the way you normally do at work: Hindi and English mixed, local product names, and units like bags, boxes and cases. Munim matches what you say to your own product list, and you see each line on the bill as you speak, so you can change anything before you save it.' },
  { q: 'Do I need an internet connection?', a: 'Yes. Munim runs online so every device sees the same bills, stock and balances. A normal mobile data connection is enough. Because everything is kept online, nothing is lost if a phone breaks or goes missing: log in on another one and carry on.' },
  { q: 'Can I bring in my existing records?', a: 'Yes. Bring in your customers, suppliers and products from Excel or CSV files, PDF lists, photos of written lists, or a Tally or Busy export. Munim works out the columns for you, and you check everything before it’s saved. Customers’ old dues and your opening stock come in too, and we help you with it.' },
  { q: 'Do I need to create GST invoices?', a: 'No. Munim is built for fast, simple bills and credit tracking. You bill, track balances and manage stock without any tax filing work. Bills show items, quantities in your own units, rates and totals, and can be printed or sent on WhatsApp.' },
  { q: 'Is my data safe?', a: 'Your business data is stored on a secure cloud database and kept separate from every other business. Staff only see what their role allows. Your data is backed up every night, and every change shows who made it and when.' },
  { q: 'How do I start?', a: 'Sign up with your name, email and shop name. Your shop is ready at once: add your products (or import them from Excel, Tally or a photo) and start billing by voice. No call, no approval and no card needed.' },
];

/* ────────────────────────────────────────────────────────────────────────── */

function usePrefersReducedMotion() {
  const [reduced, setReduced] = useState(
    () => typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches
  );
  useEffect(() => {
    const mq = window.matchMedia('(prefers-reduced-motion: reduce)');
    const on = () => setReduced(mq.matches);
    mq.addEventListener('change', on);
    return () => mq.removeEventListener('change', on);
  }, []);
  return reduced;
}

/** Catalog shown in the hero's live billing demo (matches the screenshots). */
const DEMO_CATALOG = [
  { id: 'sugar', name: 'Cheeni (Sugar) 50 kg', unit: 'BORI', price: 2150, stock: 64 },
  { id: 'atta', name: 'Aashirvaad Atta 50 kg', unit: 'BORI', price: 2480, stock: 38 },
  { id: 'oil', name: 'Fortune Soyabean Oil 15 L', unit: 'TIN', price: 1860, stock: 22 },
  { id: 'salt', name: 'Tata Salt 1 kg (25 pc)', unit: 'PETI', price: 560, stock: 41 },
  { id: 'parle', name: 'Parle-G ₹10 (48 pc)', unit: 'CASE', price: 430, stock: 7 },
  { id: 'maggi', name: 'Maggi 70 g (96 pc)', unit: 'CASE', price: 1180, stock: 15 },
];

/** What the spoken order adds to the bill, and after which word (index into HERO_WORDS) it appears. */
const DEMO_LINES = [
  { id: 'sugar', qty: 10, afterWord: 6 },
  { id: 'parle', qty: 5, afterWord: 10 },
];
const CUSTOMER_AFTER_WORD = 2;

const inr = (n: number) => n.toLocaleString('en-IN');

/** One timeline drives the voice card and the app window, so the bill builds as the words are heard. */
function useVoiceTimeline() {
  const reduced = usePrefersReducedMotion();
  const [tick, setTick] = useState(0);
  // With reduced motion everything shows the finished order.
  const words = reduced ? HERO_WORDS.length : tick;
  const done = words >= HERO_WORDS.length;

  useEffect(() => {
    if (reduced) return;
    const t = setTimeout(() => setTick((w) => (w >= HERO_WORDS.length ? 0 : w + 1)), done ? 3600 : tick === 0 ? 1000 : 260);
    return () => clearTimeout(t);
  }, [tick, done, reduced]);

  return { words, done };
}

/** The hero's voice card: highlights the spoken order word by word, then shows the result. */
function VoiceCard({ words, done }: { words: number; done: boolean }) {
  return (
    <div className="lp-voice" aria-hidden>
      <div className="lp-voice-head">
        <span className={`lp-mic${done ? '' : ' live'}`}><Mic size={16} /></span>
        <span className="lp-voice-label">{done ? 'Got it' : 'Listening…'}</span>
        <span className="lp-wave">{Array.from({ length: 14 }, (_, i) => <i key={i} style={{ animationDelay: `${i * 70}ms` }} />)}</span>
      </div>
      {/* The whole sentence is always laid out (so the card never changes size);
          words darken as they are "heard". */}
      <p className="lp-voice-text">
        “{HERO_WORDS.map((w, i) => (
          <span key={i} className={i < words ? 'heard' : undefined}>{i > 0 ? ' ' : ''}{w}</span>
        ))}”
      </p>
      {/* Both states share one spot, so the card keeps its height when the
          result wraps onto two lines on phones (the page below doesn't jump). */}
      <div className="lp-voice-result">
        <div className={done ? undefined : 'lp-off'}>
          <span><Check size={13} /> 2 items · bill ₹23,650</span>
          <span className="lp-chip-due">Sharma Kirana · on credit</span>
        </div>
        <div className={done ? 'lp-off' : undefined}>
          <span className="lp-chip-wait">Building the bill…</span>
        </div>
      </div>
    </div>
  );
}

/** A coded copy of the Billing screen whose cart fills in as the order is spoken. */
function LiveBillingScreen({ words, done }: { words: number; done: boolean }) {
  const lines = DEMO_LINES.filter((l) => words >= l.afterWord).map((l) => ({ ...l, p: DEMO_CATALOG.find((c) => c.id === l.id)! }));
  const total = lines.reduce((s, l) => s + l.qty * l.p.price, 0);
  const hasCustomer = words >= CUSTOMER_AFTER_WORD;
  const added = new Set(lines.map((l) => l.id));

  return (
    <div className="lp-app" aria-hidden>
      <div className="lp-app-bar">
        <span className="lp-app-logo" />
        <b>MUNIM</b>
        <span className="lp-app-crumb">Billing</span>
        <span className="lp-app-shop">Gupta Traders <i>RG</i></span>
      </div>
      <div className="lp-app-body">
        <div className="lp-app-catalog">
          <div className="lp-app-search">
            <Search size={13} />
            <span>{done ? 'Search products…' : 'Listening for products…'}</span>
            <span className={`lp-app-mic${done ? '' : ' live'}`}><Mic size={13} /></span>
          </div>
          <div className="lp-app-grid">
            {DEMO_CATALOG.map((c) => (
              <div key={c.id} className={`lp-app-prod${added.has(c.id) ? ' hit' : ''}`}>
                <span className={`lp-app-stock${c.stock < 10 ? ' low' : ''}`}>{c.stock < 10 ? `Low: ${c.stock}` : `${c.stock} in stock`}</span>
                <span className="lp-app-ini">{c.name[0]}</span>
                <b>{c.name}</b>
                <em>Rs. {inr(c.price)} <small>{c.unit}</small></em>
              </div>
            ))}
          </div>
        </div>
        <div className="lp-app-cart">
          <div className="lp-app-cart-head">
            <span>Active bill</span>
            <span className={`lp-app-cust${hasCustomer ? ' on' : ''}`}>{hasCustomer ? 'Sharma Kirana Store' : 'Walk-in'}</span>
          </div>
          <div className="lp-app-rows">
            {lines.length === 0 && <div className="lp-app-empty"><Mic size={16} /> Speak an order to start the bill</div>}
            {lines.map((l) => (
              <div className="lp-app-row" key={l.id}>
                <div className="lp-app-row-name">
                  <b>{l.p.name}</b>
                  <small>Rs. {inr(l.p.price)} / {l.p.unit}</small>
                </div>
                <span className="lp-app-qty">{l.qty}</span>
                <span className="lp-app-amt">₹{inr(l.qty * l.p.price)}</span>
              </div>
            ))}
          </div>
          <div className="lp-app-total">
            <span>Total</span>
            <b key={total}>₹{inr(total)}</b>
          </div>
          <div className="lp-app-pay">
            {['Cash', 'UPI', 'Credit'].map((m) => (
              <span key={m} className={done && m === 'Credit' ? 'on' : undefined}>{m}</span>
            ))}
          </div>
          <div className={`lp-app-save${done ? ' ready' : ''}`}>{done ? <><Check size={14} /> Bill saved · on credit</> : 'Save bill'}</div>
        </div>
      </div>
    </div>
  );
}

function HeroDemo() {
  const { words, done } = useVoiceTimeline();
  return (
    <div className="lp-stage">
      <div className="lp-stage-glow" aria-hidden />
      <div className="lp-stage-screen">
        <LiveBillingScreen words={words} done={done} />
      </div>
      {/* Phones get the real app screenshot in a phone frame instead of the wide demo. */}
      <PhoneFrame src="phone-billing.webp" alt="Munim Billing screen on a phone" className="lp-stage-phone" />
      <VoiceCard words={words} done={done} />
      <p className="lp-sr">Demo: saying “Sharma Kirana: ten bags of sugar, five cases of Parle-G, on credit” creates a ₹23,650 bill on credit.</p>
    </div>
  );
}

function Screen({ src, alt, eager, className = '' }: { src: string; alt: string; eager?: boolean; className?: string }) {
  return (
    <div className={`lp-screen ${className}`}>
      <img src={`${IMG}/${src}`} alt={alt} width={1600} height={1000} loading={eager ? 'eager' : 'lazy'} decoding="async" />
    </div>
  );
}

function PhoneFrame({ src, alt, className = '' }: { src: string; alt: string; className?: string }) {
  return (
    <div className={`lp-phone ${className}`}>
      <img src={`${IMG}/${src}`} alt={alt} width={600} height={1022} loading="lazy" decoding="async" />
    </div>
  );
}

function SectionHead({ kicker, title, children }: { kicker: string; title: ReactNode; children?: ReactNode }) {
  return (
    <div className="lp-head" data-reveal>
      <span className="lp-kicker">{kicker}</span>
      <h2>{title}</h2>
      {children && <p>{children}</p>}
    </div>
  );
}

/**
 * Scrolls an in-page link's section in under the sticky top bar. "How it works"
 * lands so its first step's whole screen is in the window: with the section
 * heading above it when the window is tall enough, otherwise starting at the
 * walkthrough itself.
 */
/** Where an element sits on the page (layout position, unaffected by reveal animations). */
function pageTop(el: HTMLElement) {
  let y = 0;
  for (let n: HTMLElement | null = el; n; n = n.offsetParent as HTMLElement | null) y += n.offsetTop;
  return y;
}

/**
 * Lands a section so what matters is whole on screen under the top bar (and above the phone
 * call bar when it shows): the whole section when it fits; else the first of `parts` that
 * fits, centred in the room left; else `anchor` from its top, just under the bar, skipping
 * the section's own top padding.
 */
function scrollToFit(section: HTMLElement, parts: (HTMLElement | null)[], anchor: HTMLElement | null, behavior: ScrollBehavior) {
  const GAP = 24;
  const bar = document.querySelector<HTMLElement>('.lp-nav-inner')?.offsetHeight ?? 0;
  const ctaBar = document.querySelector<HTMLElement>('.lp-mbar');
  const cta = ctaBar && getComputedStyle(ctaBar).display !== 'none' ? ctaBar.offsetHeight : 0;
  const room = window.innerHeight - bar - cta;
  if (section.offsetHeight <= room) return window.scrollTo({ top: pageTop(section) - bar, behavior });
  const fit = parts.find((p): p is HTMLElement => !!p && p.offsetHeight + 2 * GAP <= room);
  if (fit) return window.scrollTo({ top: pageTop(fit) - bar - (room - fit.offsetHeight) / 2, behavior });
  window.scrollTo({ top: pageTop(anchor ?? section) - bar - GAP, behavior });
}

/** What each menu link must show whole: Contact its form, Pricing its plan cards, the rest their content. */
function scrollToPart(target: HTMLElement, behavior: ScrollBehavior) {
  const q = (sel: string) => target.querySelector<HTMLElement>(sel);
  switch (target.id) {
    case 'contact': return scrollToFit(target, [q('.lp-contact-grid'), q('.lp-form')], q('.lp-form'), behavior);
    case 'pricing': return scrollToFit(target, [q(':scope > .lp-wrap'), q('.lp-plans')], q('.lp-plans'), behavior);
    default: {
      const wrap = q(':scope > .lp-wrap');
      return scrollToFit(target, [wrap], wrap, behavior);
    }
  }
}

function scrollToSection(target: HTMLElement, behavior: ScrollBehavior) {
  if (target.id !== 'how' && target.id !== 'top' && target.id !== 'main') return scrollToPart(target, behavior);
  // Desktop: land where the walkthrough pins, with its heading and first moment in view.
  const pin = target.id === 'how' ? pinOf(target.querySelector('.lp-how-track'), target.querySelector('.lp-how-stage')) : null;
  if (pin) return window.scrollTo({ top: pin.start, behavior });
  const day = target.id === 'how' ? target.querySelector<HTMLElement>('.lp-day') : null;
  if (!day) return target.scrollIntoView({ behavior, block: 'start' });
  const GAP = 24; // under the top bar
  // Layout positions (pageTop) rather than on-screen ones: the heading may still be
  // mid fade-in, shifted down by its reveal animation.
  const headTop = pageTop(target.querySelector<HTMLElement>('.lp-head')!);
  const dayTop = pageTop(day);
  // The first step ends with its text (which holds its screen on phones) or the
  // screen panel beside it, which starts at the top of the walkthrough.
  const firstText = day.querySelector<HTMLElement>('.lp-day-text')!;
  const panel = day.querySelector<HTMLElement>('.lp-day-panel');
  const end = Math.max(pageTop(firstText) + firstText.offsetHeight, panel?.offsetParent ? dayTop + panel.offsetHeight : 0);
  // The bar row only: the phone menu, when open, hangs below it inside the header.
  const bar = document.querySelector<HTMLElement>('.lp-nav-inner')?.offsetHeight ?? 0;
  const ctaBar = document.querySelector<HTMLElement>('.lp-mbar');
  const ctaHeight = ctaBar && getComputedStyle(ctaBar).display !== 'none' ? ctaBar.offsetHeight : 0;
  const room = window.innerHeight - bar - ctaHeight;
  // With the heading when it fits too, leaving a little space under the screen's caption.
  const from = GAP + end - headTop + 12 <= room ? headTop : dayTop;
  window.scrollTo({ top: from - bar - GAP, behavior });
}

/**
 * The walkthrough's pinned stretch on desktop: the scroll position where it
 * pins, how long it stays pinned, and how far through that the page is. Null
 * when it doesn't pin (phones and tablets).
 */
function pinOf(track: HTMLElement | null, stage: HTMLElement | null) {
  if (!track || !stage) return null;
  const distance = track.offsetHeight - stage.offsetHeight;
  if (distance <= 0) return null;
  const start = track.getBoundingClientRect().top + window.scrollY - parseFloat(getComputedStyle(stage).top);
  return { start, distance, progress: Math.min(1, Math.max(0, (window.scrollY - start) / distance)) };
}

/**
 * "A wholesaler's day": four moments. On desktop the whole section (heading,
 * moments and screen) pins under the top bar as soon as it reaches it, and
 * scrolling on moves through the moments in place; once the last one has shown
 * the page carries on. On narrower screens nothing pins: each moment shows its
 * own screenshot inline and the one crossing the middle of the screen is active.
 */
function DaySection() {
  const [active, setActive] = useState(0);
  const trackRef = useRef<HTMLDivElement>(null);
  const stageRef = useRef<HTMLDivElement>(null);
  const stepRefs = useRef<(HTMLLIElement | null)[]>([]);

  useEffect(() => {
    // Desktop: where the pinned stretch starts and how long it lasts, measured on load and
    // on resize only, so scrolling reads nothing but the scroll position (no layout work
    // each frame, which made the moments stutter while one was opening).
    let pin: { start: number; distance: number } | null = null;
    let frame = 0;
    const update = () => {
      frame = 0;
      if (!pin) return;
      const progress = Math.min(1, Math.max(0, (window.scrollY - pin.start) / pin.distance));
      setActive(Math.min(DAY.length - 1, Math.floor(progress * DAY.length)));
    };
    const schedule = () => { if (!frame) frame = requestAnimationFrame(update); };
    const measure = () => { pin = pinOf(trackRef.current, stageRef.current); schedule(); };
    measure();
    // Content above (images, fonts) settling moves where the stretch starts.
    const sizes = 'ResizeObserver' in window ? new ResizeObserver(measure) : null;
    sizes?.observe(document.body);
    // Narrower screens (nothing pins): the moment crossing the middle of the window is active.
    const middle = 'IntersectionObserver' in window ? new IntersectionObserver((entries) => {
      if (pin) return;
      for (const e of entries) {
        const i = stepRefs.current.indexOf(e.target as HTMLLIElement);
        if (e.isIntersecting && i >= 0) setActive(i);
      }
    }, { rootMargin: '-50% 0px -50% 0px' }) : null;
    stepRefs.current.forEach((el) => el && middle?.observe(el));
    window.addEventListener('scroll', schedule, { passive: true });
    window.addEventListener('resize', measure);
    return () => {
      cancelAnimationFrame(frame);
      sizes?.disconnect();
      middle?.disconnect();
      window.removeEventListener('scroll', schedule);
      window.removeEventListener('resize', measure);
    };
  }, []);

  const goTo = (i: number) => {
    const pin = pinOf(trackRef.current, stageRef.current);
    // Pinned: the middle of that moment's share of the pinned stretch.
    if (pin) window.scrollTo({ top: pin.start + ((i + 0.5) / DAY.length) * pin.distance, behavior: 'smooth' });
    else stepRefs.current[i]?.scrollIntoView({ block: 'center', behavior: 'smooth' });
  };

  return (
    <section className="lp-section lp-how" id="how">
      <div ref={trackRef} className="lp-how-track" style={{ ['--lp-steps' as string]: DAY.length }}>
        <div ref={stageRef} className="lp-how-stage">
          <div className="lp-wrap">
            <SectionHead kicker="How it works" title="A wholesaler’s day, from first call to last payment">
              Munim follows the way your business already runs: order, dispatch, bill, collect.
            </SectionHead>
            <div className="lp-day" style={{ ['--lp-progress' as string]: `${((active + 1) / DAY.length) * 100}%` }}>
              <ol className="lp-day-steps">
                {DAY.map((s, i) => (
                  <li
                    key={s.time}
                    ref={(el) => { stepRefs.current[i] = el; }}
                    className={`lp-day-step${i === active ? ' on' : ''}${i <= active ? ' reached' : ''}`}
                  >
                    <button type="button" className="lp-day-dot" onClick={() => goTo(i)} aria-label={`Show ${s.time}: ${s.title}`}>
                      {i + 1}
                    </button>
                    <div className="lp-day-text">
                      <span className="lp-day-time">{s.time}</span>
                      <h3>{s.title}</h3>
                      <div className="lp-day-more"><p>{s.body}</p></div>
                      <Screen src={s.img} alt={s.alt} className="lp-day-inline" />
                    </div>
                  </li>
                ))}
              </ol>
              <div className="lp-day-panel" aria-live="polite">
                <div className="lp-day-stack">
                  {DAY.map((s, i) => (
                    <div key={s.img} className={`lp-day-img${i === active ? ' on' : ''}`} aria-hidden={i !== active}>
                      <Screen src={s.img} alt={s.alt} />
                    </div>
                  ))}
                </div>
                <div className="lp-day-caption">
                  <span>{DAY[active].time}</span> {DAY[active].title}
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}

/* ────────────────────────────────────────────────────────────────────────── */

export default function LandingPage() {
  const { user, hasPermission } = useAuth();
  // With an address per firm, the sign-in is on the base address and the firm chooser on the app's.
  const appHref = isMultiHost() ? (user ? appUrl('/') : signInUrl('/login')) : user ? firstAccessiblePath(hasPermission) : '/login';
  const rootRef = useRef<HTMLDivElement>(null);
  const heroRef = useRef<HTMLElement>(null);
  const [menuOpen, setMenuOpen] = useState(false);
  const [pastHero, setPastHero] = useState(false);
  // The phone bar's only job is to reach the form, so it hides while the form is on screen.
  const [atContact, setAtContact] = useState(false);
  const replacedDrawn = useRef(false);

  // On the base address the page arrives drawn at build time (landing.html: vite.config.ts,
  // landingPageFile), outside the app's #root, which stays hidden while the app starts. This
  // page takes its place before the browser paints again, so nothing flashes.
  useLayoutEffect(() => {
    const drawn = document.getElementById('prerendered');
    if (!drawn) return;
    document.getElementById('root')?.removeAttribute('hidden');
    drawn.remove();
    replacedDrawn.current = true;
  }, []);

  // Reveal-on-scroll. Content is visible by default; only once this runs do
  // [data-reveal] elements start hidden, so nothing stays invisible without JS.
  // After the drawn page, what's on screen or above it was seen already: it stays
  // shown (measured before lp-js hides anything).
  useEffect(() => {
    const root = rootRef.current;
    if (!root || !('IntersectionObserver' in window)) return;
    const items = [...root.querySelectorAll('[data-reveal]')];
    const seen = replacedDrawn.current ? items.filter((el) => el.getBoundingClientRect().top < window.innerHeight) : [];
    seen.forEach((el) => el.classList.add('lp-in'));
    root.classList.add('lp-js');
    const io = new IntersectionObserver(
      (entries) => entries.forEach((e) => {
        if (e.isIntersecting) { e.target.classList.add('lp-in'); io.unobserve(e.target); }
      }),
      { threshold: 0.1, rootMargin: '0px 0px -8% 0px' }
    );
    items.forEach((el) => { if (!seen.includes(el)) io.observe(el); });
    return () => io.disconnect();
  }, []);

  // In-page links (#how, #pricing …) scroll smoothly to their section without
  // writing the #fragment into the address bar, so the URL stays clean.
  useEffect(() => {
    const root = rootRef.current;
    if (!root) return;
    const onClick = (e: MouseEvent) => {
      if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      const link = (e.target as HTMLElement).closest('a[href^="#"]');
      if (!link || !root.contains(link)) return;
      const id = link.getAttribute('href')!.slice(1);
      const target = id ? document.getElementById(id) : null;
      if (!target) return;
      e.preventDefault();
      // A frame later, once the phone menu has closed: while open it pushes the page down.
      requestAnimationFrame(() => scrollToSection(target, 'smooth'));
      if (id === 'main') target.focus({ preventScroll: true });
    };
    root.addEventListener('click', onClick);
    // Arriving with an old #fragment (e.g. a bookmarked /#how): jump there, then drop it from the URL.
    if (window.location.hash) {
      const target = document.getElementById(window.location.hash.slice(1));
      if (target) scrollToSection(target, 'auto');
      window.history.replaceState(null, '', window.location.pathname + window.location.search);
    }
    return () => root.removeEventListener('click', onClick);
  }, []);

  // The phone CTA bar appears once the hero (and its own CTA) has scrolled away.
  useEffect(() => {
    const hero = heroRef.current;
    if (!hero || !('IntersectionObserver' in window)) return;
    const io = new IntersectionObserver(([e]) => setPastHero(!e.isIntersecting), { threshold: 0 });
    io.observe(hero);
    return () => io.disconnect();
  }, []);

  useEffect(() => {
    const contact = document.getElementById('contact');
    if (!contact || !('IntersectionObserver' in window)) return;
    const io = new IntersectionObserver(([e]) => setAtContact(e.isIntersecting), { threshold: 0 });
    io.observe(contact);
    return () => io.disconnect();
  }, []);

  const closeMenu = () => setMenuOpen(false);
  const showBar = pastHero && !atContact && !menuOpen;
  const navLinks: [string, string][] = [['#how', 'How it works'], ['#devices', 'Devices'], ['#features', 'Features'], ['#faq', 'FAQ']];

  return (
    <div className="lp-root" ref={rootRef}>
      <style>{CSS}</style>
      <a className="lp-skip" href="#main">Skip to content</a>

      {/* ── Nav ─────────────────────────────────────────────────────────── */}
      <header className="lp-nav">
        <div className="lp-wrap lp-nav-inner">
          <a className="lp-brand" href="#top" onClick={closeMenu}>
            <span className="lp-brand-mark" aria-hidden />
            <span className="lp-brand-name">MUNIM</span>
          </a>
          <nav className="lp-nav-links" aria-label="Sections">
            {navLinks.map(([href, label]) => <a key={href} href={href}>{label}</a>)}
          </nav>
          <div className="lp-nav-cta">
            <HostLink href={appHref} className="lp-link-quiet">Log in</HostLink>
            <Link to="/signup" className="lp-btn primary sm lp-hide-sm">
              <UserPlus size={15} /> Sign up free
            </Link>
            <button
              type="button"
              className="lp-menu-btn"
              aria-expanded={menuOpen}
              aria-controls="lp-menu"
              aria-label={menuOpen ? 'Close menu' : 'Open menu'}
              onClick={() => setMenuOpen((o) => !o)}
            >
              {menuOpen ? <X size={20} /> : <Menu size={20} />}
            </button>
          </div>
        </div>
        <div id="lp-menu" className="lp-menu" hidden={!menuOpen}>
          {navLinks.map(([href, label]) => <a key={href} href={href} onClick={closeMenu}>{label}</a>)}
          <Link to="/signup" className="lp-btn primary" onClick={closeMenu}>
            <UserPlus size={16} /> Sign up free
          </Link>
        </div>
      </header>

      <main id="main" tabIndex={-1}>
        {/* ── Hero ──────────────────────────────────────────────────────── */}
        <section className="lp-hero" id="top" ref={heroRef}>
          <div className="lp-hero-bg" aria-hidden />
          <div className="lp-wrap lp-hero-grid">
            <div className="lp-hero-copy">
              <span className="lp-eyebrow"><span className="lp-eyebrow-dot" /> Voice billing for wholesale traders</span>
              <h1>
                Speak the order.
                <br />
                <span className="lp-h1-accent">Get the bill.</span>
              </h1>
              <p className="lp-lede">
                Say the order out loud. Munim finds the items, writes the bill in bags, boxes and cases,
                reduces your stock and updates the customer’s balance. No typing.
              </p>
              <div className="lp-hero-actions">
                <Link to="/signup" className="lp-btn primary lg">
                  <UserPlus size={18} /> Sign up free
                </Link>
                <a href="#how" className="lp-btn ghost lg">See how it works <ArrowRight size={16} /></a>
              </div>
              <ul className="lp-proof">
                <li><Check size={15} /> Understands Hindi and English</li>
                <li><Check size={15} /> Unlimited phones &amp; staff</li>
                <li><Check size={15} /> Credit ledger built in</li>
                <li><Check size={15} /> Stock in bags, boxes and cases</li>
              </ul>
            </div>

            <HeroDemo />
          </div>
        </section>

        {/* ── Highlights ────────────────────────────────────────────────── */}
        <section className="lp-strip" aria-label="Highlights">
          <div className="lp-wrap lp-strip-row">
            <div><span className="lp-ficon"><Mic size={18} /></span><span><b>Voice billing</b> in Hindi and English</span></div>
            <div><span className="lp-ficon"><Smartphone size={18} /></span><span><b>Every device</b> on one subscription</span></div>
            <div><span className="lp-ficon"><Users size={18} /></span><span><b>Staff logins</b> with roles</span></div>
            <div><span className="lp-ficon"><Wallet size={18} /></span><span><b>Credit</b> tracked per customer</span></div>
          </div>
        </section>

        {/* ── A wholesaler's day ───────────────────────────────────────── */}
        <DaySection />

        {/* ── Devices ──────────────────────────────────────────────────── */}
        <section className="lp-section lp-dark" id="devices">
          <div className="lp-wrap lp-devices">
            <div className="lp-devices-copy" data-reveal>
              <span className="lp-kicker">Every phone. Every staff member.</span>
              <h2>Your whole team on one ledger</h2>
              <p>
                You at the shop, your accountant at the warehouse, salesmen on the road. Everyone works from their own phone,
                and every bill and payment shows up for the others straight away.
              </p>
              <ul className="lp-ticks">
                <li><Check size={16} /> Each person gets a login and a role</li>
                <li><Check size={16} /> Works on phones, tablets and computers</li>
              </ul>
            </div>
            <div className="lp-devices-visual" data-reveal>
              <PhoneFrame src="phone-billing.webp" alt="Billing on a salesman's phone" className="lp-dev-phone b" />
            </div>
          </div>
        </section>

        {/* ── Features ─────────────────────────────────────────────────── */}
        <section className="lp-section" id="features">
          <div className="lp-wrap">
            <SectionHead kicker="Features" title="Everything a wholesale counter needs. Nothing it doesn’t." />
            <div className="lp-features">
              <article className="lp-feature lp-feature-wide" data-reveal>
                <div className="lp-feature-text">
                  <span className="lp-ficon"><Mic size={20} /></span>
                  <h3>{FEATURES[0].title}</h3>
                  <p>{FEATURES[0].body}</p>
                </div>
                <img src={`${IMG}/app-billing-cart.webp`} alt="Active bill with 10 bags of sugar, 5 cases of Parle-G, 4 boxes of Tata Salt and 2 tins of soybean oil" width={734} height={652} loading="lazy" decoding="async" />
              </article>
              {FEATURES.slice(1).map(({ icon: Icon, title, body }) => (
                <article className="lp-feature" key={title} data-reveal>
                  <span className="lp-ficon"><Icon size={20} /></span>
                  <h3>{title}</h3>
                  <p>{body}</p>
                </article>
              ))}
            </div>
          </div>
        </section>

        {/* ── FAQ ──────────────────────────────────────────────────────── */}
        <section className="lp-section" id="faq">
          <div className="lp-wrap">
            <SectionHead kicker="FAQ" title="Common questions" />
            <div className="lp-faq" data-reveal>
              {FAQ.map(({ q, a }) => (
                <details key={q}>
                  <summary>{q}<ChevronDown size={18} aria-hidden /></summary>
                  <p>{a}</p>
                </details>
              ))}
            </div>
          </div>
        </section>

        {/* ── Start: sign up yourself, no call or approval needed ─────────── */}
        <section className="lp-final" id="contact">
          <div className="lp-wrap" data-reveal>
            <span className="lp-kicker">Start now</span>
            <h2>Make your first voice bill in two minutes.</h2>
            <p>Sign up with your name, email and shop name. Your shop is ready at once: add your products and start billing by voice.</p>
            <div className="lp-hero-actions" style={{ justifyContent: 'center' }}>
              <Link to="/signup" className="lp-btn primary lg"><UserPlus size={18} /> Sign up free</Link>
              <HostLink href={appHref} className="lp-btn ghost lg">Log in</HostLink>
            </div>
          </div>
        </section>
      </main>

      {/* ── Footer ─────────────────────────────────────────────────────── */}
      <footer className="lp-footer">
        <div className="lp-wrap lp-footer-inner">
          <div className="lp-footer-brand">
            <a className="lp-brand" href="#top">
              <span className="lp-brand-mark" aria-hidden />
              <span className="lp-brand-name">MUNIM</span>
            </a>
            <p>Voice billing, stock and credit ledger for wholesale traders.</p>
          </div>
          <nav className="lp-footer-col" aria-label="Product">
            <p className="lp-footer-head">Product</p>
            <ul>
              {navLinks.filter(([href]) => href !== '#faq').map(([href, label]) => (
                <li key={href}><a href={href}>{label}</a></li>
              ))}
            </ul>
          </nav>
          <nav className="lp-footer-col" aria-label="Get started">
            <p className="lp-footer-head">Get started</p>
            <ul>
              <li><Link className="lp-footer-cta" to="/signup"><UserPlus size={15} /> Sign up free</Link></li>
              <li><HostLink href={appHref}>Log in</HostLink></li>
              <li><a href="#faq">FAQ</a></li>
            </ul>
          </nav>
        </div>
        <div className="lp-wrap lp-footer-base">
          <span>© {new Date().getFullYear()} Munim. All rights reserved.</span>
          <span>Made for India’s wholesale traders</span>
        </div>
      </footer>

      {/* ── Phone CTA bar ──────────────────────────────────────────────── */}
      <div className={`lp-mbar${showBar ? ' show' : ''}`} aria-hidden={!showBar}>
        <Link to="/signup" className="lp-btn primary block" tabIndex={showBar ? 0 : -1}>
          <UserPlus size={17} /> Sign up free
        </Link>
      </div>
    </div>
  );
}

/* ────────────────────────────────────────────────────────────────────────────
   Styles — scoped under .lp-root, built on the app's tokens (index.css):
   warm off-white --bg, white --surface cards, warm --ink text, terracotta
   primary buttons (--color-primary family), orange --accent for the brand,
   and warm-ink dark bands like the app's active sidebar item. Inter only,
   extra-bold with tight tracking for headings, as on the app's page titles.
   ──────────────────────────────────────────────────────────────────────────── */
const CSS = `
.lp-root{
  /* Terracotta from the app's --color-primary (#d97757), deepened slightly so
     white button text passes contrast. */
  --lp-primary:#bd5733;
  --lp-primary-hover:#a94a29;
  --lp-primary-soft:var(--color-primary-container, #f6dfd2);
  --lp-accent-ink:oklch(54% 0.15 45);
  --lp-dark:var(--ink);
  --lp-dark-2:oklch(28% 0.016 60);
  --lp-on-dark:oklch(97% 0.006 75);
  --lp-on-dark-2:oklch(82% 0.012 70);
  --lp-radius:var(--r-lg, 16px);
  background:var(--bg);
  color:var(--ink);
  font-family:'Inter', system-ui, -apple-system, 'Segoe UI', sans-serif;
  font-size:16px;
  line-height:1.6;
  -webkit-font-smoothing:antialiased;
  /* Safety net: nothing on this page may ever cause sideways scrolling.
     clip (not hidden) keeps the sticky nav and sticky day panel working. */
  overflow-x:clip;
  overflow-wrap:break-word;
}
.lp-root *{ box-sizing:border-box; }
.lp-root img{ display:block; max-width:100%; height:auto; }
.lp-root :is(.lp-plan,.lp-faq,.lp-feature,.lp-devices-copy,.lp-devices-visual,.lp-hero-copy,.lp-stage,.lp-day-text,.lp-head){ min-width:0; }
.lp-root a{ color:inherit; text-decoration:none; }
.lp-root h1,.lp-root h2,.lp-root h3{ color:var(--ink); margin:0; text-wrap:balance; font-weight:800; letter-spacing:-0.035em; }
:where(.lp-root) p{ margin:0; }
.lp-root :focus-visible{ outline:3px solid var(--accent); outline-offset:3px; border-radius:6px; }
.lp-wrap{ width:100%; max-width:1280px; margin:0 auto; padding-left:max(24px, env(safe-area-inset-left, 0px)); padding-right:max(24px, env(safe-area-inset-right, 0px)); }
.lp-skip{ position:absolute; left:-9999px; top:8px; z-index:100; background:var(--ink); color:var(--lp-on-dark) !important; padding:8px 14px; border-radius:8px; }
.lp-skip:focus{ left:12px; }

/* Buttons */
.lp-btn{ display:inline-flex; align-items:center; justify-content:center; gap:9px; border-radius:var(--r-md, 12px); font-weight:600; font-size:15px; line-height:1; padding:13px 20px; border:1.5px solid transparent; cursor:pointer; transition:background .15s, border-color .15s, transform .15s, box-shadow .15s; white-space:nowrap; }
.lp-btn.sm{ padding:10px 15px; font-size:14px; }
.lp-btn.lg{ padding:18px 26px; font-size:16.5px; border-radius:14px; }
.lp-btn.block{ display:flex; width:100%; }
.lp-btn.primary{ background:var(--lp-primary); color:#fff; box-shadow:0 10px 24px -12px oklch(55% 0.15 40 / .7); }
.lp-btn.primary:hover{ background:var(--lp-primary-hover); }
.lp-btn.primary:active{ transform:translateY(1px); }
.lp-btn.ghost{ border-color:var(--line-2); color:var(--ink); background:var(--surface); }
.lp-btn.ghost:hover{ border-color:var(--ink-3); }

/* Nav */
.lp-nav{ position:sticky; top:0; z-index:40; background:oklch(98.5% 0.006 75 / .94); border-bottom:1px solid var(--line); backdrop-filter:saturate(1.3) blur(10px); }
.lp-nav-inner{ display:flex; align-items:center; gap:32px; height:72px; }
.lp-brand{ display:inline-flex; align-items:center; gap:11px; }
.lp-brand-mark{ width:32px; height:32px; flex-shrink:0; background:url('/tile-small.svg') center / 100% 100% no-repeat; }
.lp-brand-name{ font-weight:800; font-size:17px; letter-spacing:-0.01em; }
.lp-nav-links{ display:flex; gap:28px; }
.lp-nav-links a{ font-size:15px; font-weight:500; color:var(--ink-2); }
.lp-nav-links a:hover{ color:var(--ink); }
.lp-nav-cta{ margin-left:auto; display:flex; align-items:center; gap:18px; }
.lp-link-quiet{ font-size:15px; font-weight:600; color:var(--ink-2); }
.lp-link-quiet:hover{ color:var(--ink); }
.lp-menu-btn{ display:none; width:44px; height:44px; border-radius:12px; border:1px solid var(--line-2); background:var(--surface); color:var(--ink); align-items:center; justify-content:center; cursor:pointer; }
.lp-menu{ display:none; }

/* Hero */
.lp-hero{ position:relative; overflow:hidden; padding:72px 0 96px; }
.lp-hero-bg{ position:absolute; inset:0; pointer-events:none;
  background:
    radial-gradient(45% 60% at 78% 30%, oklch(93% 0.05 60 / .9), transparent 70%),
    repeating-linear-gradient(180deg, transparent 0 43px, var(--line) 43px 44px);
  -webkit-mask-image:linear-gradient(180deg, #000 0%, #000 60%, transparent 100%);
  mask-image:linear-gradient(180deg, #000 0%, #000 60%, transparent 100%);
}
/* One frame: copy on the left, the product on the right, both above the fold. */
.lp-hero-grid{ position:relative; display:grid; grid-template-columns:minmax(0, 0.92fr) minmax(0, 1.08fr); gap:64px; align-items:center; min-height:min(calc(100vh - 72px - 168px), 680px); }
.lp-hero-copy{ position:relative; display:grid; justify-items:start; }
.lp-eyebrow{ display:inline-flex; align-items:center; gap:10px; font-size:14px; font-weight:600; color:var(--ink-2); background:var(--surface); border:1px solid var(--line-2); padding:8px 16px 8px 12px; border-radius:999px; box-shadow:var(--shadow-1); }
.lp-eyebrow-dot{ width:8px; height:8px; border-radius:50%; background:var(--accent); box-shadow:0 0 0 4px oklch(70% 0.17 55 / .2); }
.lp-hero h1{ margin-top:26px; font-size:clamp(3rem, 5.1vw, 4.7rem); line-height:.98; letter-spacing:-0.05em; padding-bottom:.06em; }
.lp-h1-accent{ color:var(--lp-accent-ink); }
.lp-lede{ margin-top:26px; font-size:clamp(1.08rem, 1.5vw, 1.25rem); color:var(--ink-2); max-width:32em; }
.lp-hero-actions{ display:flex; flex-wrap:wrap; gap:14px; margin-top:34px; }
.lp-proof{ list-style:none; padding:0; margin:26px 0 0; display:grid; grid-template-columns:repeat(2, max-content); gap:12px 32px; color:var(--ink-2); font-size:15px; font-weight:500; }
.lp-proof li{ display:inline-flex; align-items:center; gap:7px; }
.lp-proof svg{ color:var(--ok); }

.lp-stage{ position:relative; margin:0 0 96px; }
.lp-stage-glow{ position:absolute; inset:4% 0 -8%; border-radius:40px; background:radial-gradient(closest-side, oklch(75% 0.14 55 / .45), transparent); filter:blur(30px); pointer-events:none; }
.lp-stage-screen{ position:relative; border-radius:18px; border:9px solid var(--ink); overflow:hidden; background:var(--surface); box-shadow:var(--shadow-3), 0 40px 80px -40px oklch(22% 0.012 60 / .45); }
.lp-phone{ border:7px solid var(--ink); border-radius:30px; overflow:hidden; background:var(--surface); box-shadow:var(--shadow-3); }
.lp-phone img{ width:100%; }
.lp-stage-phone{ display:none; }
.lp-voice{ position:absolute; left:-7%; bottom:-24%; width:min(380px, 56%); text-align:left; background:var(--surface); border:1px solid var(--line-2); border-radius:18px; padding:16px 18px; box-shadow:var(--shadow-3); }
.lp-voice-head{ display:flex; align-items:center; gap:12px; }
.lp-mic{ width:34px; height:34px; border-radius:50%; display:grid; place-items:center; background:var(--lp-primary); color:#fff; flex-shrink:0; }
.lp-mic.live{ animation:lpPulse 1.4s ease-out infinite; }
.lp-voice-label{ font-size:13.5px; font-weight:600; color:var(--ink-2); }
.lp-wave{ margin-left:auto; display:flex; align-items:center; gap:3px; height:22px; }
.lp-wave i{ display:block; width:3px; height:6px; border-radius:2px; background:var(--accent); animation:lpWave 1s ease-in-out infinite; }
.lp-voice .lp-voice-text{ margin-top:20px; font-size:15.5px; font-weight:500; line-height:1.45; color:var(--ink-4); }
.lp-voice-text .heard{ color:var(--ink); transition:color .15s; }
.lp-voice-result{ display:grid; margin-top:16px; font-size:12.5px; font-weight:600; }
.lp-voice-result > div{ grid-area:1 / 1; display:flex; flex-wrap:wrap; align-content:flex-start; white-space:nowrap; gap:8px; }
.lp-voice-result > .lp-off{ visibility:hidden; }
.lp-voice-result span{ display:inline-flex; align-items:center; gap:5px; padding:5px 10px; border-radius:999px; background:var(--ok-soft); color:oklch(40% 0.11 155); }
.lp-voice-result > :not(.lp-off) span{ animation:lpChip .3s ease; }
.lp-voice-result .lp-chip-due{ background:var(--lp-primary-soft); color:var(--lp-accent-ink); }
.lp-voice-result .lp-chip-wait{ background:var(--surface-2); color:var(--ink-3); }

/* Live billing demo in the hero (a coded copy of the Billing screen) */
.lp-sr{ position:absolute; width:1px; height:1px; overflow:hidden; clip:rect(0 0 0 0); white-space:nowrap; }
.lp-app{ display:grid; grid-template-rows:auto 1fr; aspect-ratio:16 / 10.4; background:var(--bg); font-size:12px; line-height:1.35; color:var(--ink); }
.lp-app-bar{ display:flex; align-items:center; gap:8px; padding:9px 14px; background:var(--surface); border-bottom:1px solid var(--line); }
.lp-app-bar b{ font-size:12px; font-weight:800; letter-spacing:.02em; }
.lp-app-logo{ width:18px; height:18px; flex-shrink:0; background:url('/tile-small.svg') center / 100% 100% no-repeat; }
.lp-app-crumb{ margin-left:6px; padding:3px 9px; border-radius:999px; background:var(--ink); color:var(--lp-on-dark); font-weight:600; font-size:11px; }
.lp-app-shop{ margin-left:auto; display:inline-flex; align-items:center; gap:7px; font-weight:600; font-size:11px; color:var(--ink-2); }
.lp-app-shop i{ font-style:normal; width:22px; height:22px; border-radius:50%; display:grid; place-items:center; background:oklch(60% 0.12 290); color:#fff; font-size:9px; font-weight:700; }
.lp-app-body{ display:grid; grid-template-columns:minmax(0, 1.25fr) minmax(0, 1fr); min-height:0; }
.lp-app-catalog{ padding:12px; display:grid; grid-template-rows:auto 1fr; gap:10px; min-width:0; min-height:0; }
.lp-app-search{ display:flex; align-items:center; gap:8px; padding:7px 7px 7px 11px; border-radius:10px; background:var(--surface-2); color:var(--ink-3); font-size:11.5px; }
.lp-app-search span:nth-child(2){ flex:1; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.lp-app-mic{ width:26px; height:26px; border-radius:50%; display:grid; place-items:center; border:1px solid var(--line-2); background:var(--surface); color:var(--ink-2); flex-shrink:0; }
.lp-app-mic.live{ background:var(--lp-primary); border-color:var(--lp-primary); color:#fff; animation:lpPulse 1.4s ease-out infinite; }
.lp-app-grid{ display:grid; grid-template-columns:repeat(3, minmax(0, 1fr)); gap:8px; align-content:start; }
.lp-app-prod{ position:relative; display:grid; gap:3px; padding:9px; border-radius:10px; background:var(--surface); border:1.5px solid var(--line); transition:border-color .3s, box-shadow .3s, transform .3s; min-width:0; }
.lp-app-prod.hit{ border-color:var(--lp-primary); box-shadow:0 8px 20px -12px oklch(55% 0.15 40 / .7); transform:translateY(-2px); }
.lp-app-prod b{ font-size:10.5px; font-weight:600; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.lp-app-prod em{ font-style:normal; font-size:10.5px; font-weight:700; color:var(--lp-primary); }
.lp-app-prod em small{ font-size:8.5px; color:var(--ink-3); font-weight:600; }
.lp-app-stock{ justify-self:start; font-size:8.5px; font-weight:700; padding:2px 6px; border-radius:5px; background:oklch(60% 0.15 250); color:#fff; }
.lp-app-stock.low{ background:oklch(72% 0.15 70); }
.lp-app-ini{ width:28px; height:28px; margin:4px auto 2px; border-radius:8px; display:grid; place-items:center; background:var(--surface-2); color:var(--ink-3); font-weight:600; }
.lp-app-cart{ display:grid; grid-template-rows:auto 1fr auto auto auto; gap:9px; padding:12px 14px; background:var(--surface); border-left:1px solid var(--line); min-width:0; min-height:0; }
.lp-app-cart-head{ display:flex; align-items:center; justify-content:space-between; gap:8px; font-weight:700; }
.lp-app-cust{ font-size:10.5px; font-weight:600; padding:4px 9px; border-radius:8px; border:1px solid var(--line-2); color:var(--ink-3); white-space:nowrap; transition:all .3s; }
.lp-app-cust.on{ color:var(--ink); border-color:var(--lp-primary); background:var(--lp-primary-soft); }
.lp-app-rows{ display:grid; align-content:start; gap:6px; min-height:0; overflow:hidden; }
.lp-app-empty{ display:grid; justify-items:center; gap:6px; padding:18px 8px; border:1.5px dashed var(--line-2); border-radius:10px; color:var(--ink-3); font-size:11px; text-align:center; }
.lp-app-row{ display:grid; grid-template-columns:minmax(0, 1fr) auto auto; align-items:center; gap:8px; padding:8px 9px; border-radius:9px; background:var(--bg); animation:lpRowIn .35s ease; }
.lp-app-row-name{ display:grid; min-width:0; }
.lp-app-row-name b{ font-size:11px; font-weight:600; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.lp-app-row-name small{ font-size:9.5px; color:var(--ink-3); }
.lp-app-qty{ min-width:26px; text-align:center; padding:3px 6px; border-radius:6px; background:var(--surface); border:1px solid var(--line-2); font-weight:700; font-size:11px; }
.lp-app-amt{ font-weight:700; font-size:11.5px; font-variant-numeric:tabular-nums; }
.lp-app-total{ display:flex; justify-content:space-between; align-items:baseline; padding-top:9px; border-top:1px dashed var(--line-2); font-weight:600; color:var(--ink-2); }
.lp-app-total b{ font-size:17px; font-weight:800; color:var(--ink); font-variant-numeric:tabular-nums; animation:lpPop .35s ease; }
.lp-app-pay{ display:grid; grid-template-columns:repeat(3, 1fr); gap:5px; }
.lp-app-pay span{ text-align:center; padding:6px 0; border-radius:8px; border:1px solid var(--line-2); font-size:10.5px; font-weight:600; color:var(--ink-3); transition:all .3s; }
.lp-app-pay span.on{ background:var(--ink); border-color:var(--ink); color:var(--lp-on-dark); }
.lp-app-save{ display:flex; align-items:center; justify-content:center; gap:6px; padding:9px; border-radius:10px; background:var(--surface-2); color:var(--ink-3); font-weight:700; font-size:11.5px; transition:all .3s; }
.lp-app-save.ready{ background:var(--lp-primary); color:#fff; }
@keyframes lpRowIn{ from{ opacity:0; transform:translateY(-6px) scale(.98); } to{ opacity:1; transform:none; } }
@keyframes lpPop{ 0%{ transform:scale(1.12); color:var(--lp-primary); } 100%{ transform:none; } }

/* Highlights */
.lp-strip{ border-top:1px solid var(--line); border-bottom:1px solid var(--line); background:var(--surface); }
.lp-strip-row{ display:grid; grid-template-columns:repeat(4, minmax(0, 1fr)); gap:20px; padding-block:28px; }
.lp-strip-row > div{ display:flex; align-items:center; gap:12px; font-size:15px; color:var(--ink-2); line-height:1.4; }
.lp-strip-row b{ color:var(--ink); font-weight:700; }

/* Sections */
.lp-section{ padding:128px 0; scroll-margin-top:72px; }
.lp-tint{ background:var(--surface-2); }
.lp-head{ max-width:820px; margin:0 auto min(64px, 7vh); text-align:center; }
.lp-kicker{ display:inline-block; font-size:13px; font-weight:700; letter-spacing:.1em; text-transform:uppercase; color:var(--lp-accent-ink); }
.lp-head h2,.lp-section h2{ font-size:clamp(2.1rem, min(4.4vw, 6.4vh), 3.6rem); line-height:1.04; margin-top:12px; }
.lp-head p{ margin-top:18px; font-size:1.15rem; color:var(--ink-2); }

/* Day — scroll-driven */
/* Desktop: the whole walkthrough pins under the 73px top bar. The track's extra
   height (45vh a moment) is the scrolling that moves through the moments. */
.lp-how-track{ height:calc(100vh - 73px + var(--lp-steps) * 45vh); }
.lp-how-stage{ position:sticky; top:73px; height:calc(100vh - 73px); }
/* Roughly centred on tall windows (about 760px of content), by window height
   alone so the heading never shifts while the moments change. */
.lp-how-stage > .lp-wrap{ padding-top:max(20px, calc((100vh - 833px) / 2)); }
.lp-day{ position:relative; display:grid; grid-template-columns:minmax(0, 0.78fr) minmax(0, 1.22fr); gap:64px; align-items:start; }
.lp-day-steps{ position:relative; list-style:none; margin:0; padding:0 0 0 64px; }
.lp-day-step{ position:relative; padding-bottom:22px; }
.lp-day-step:last-child{ padding-bottom:0; }
/* The line from each moment's dot down to the next; filled up to the active one. */
.lp-day-step::before{ content:''; position:absolute; left:-43px; top:44px; bottom:0; width:2px; border-radius:2px; background:var(--line-2); transition:background .4s ease; }
.lp-day-step:last-child::before{ display:none; }
.lp-day-step.reached::before{ background:var(--accent); }
@media (max-height: 720px){ .lp-day-step{ padding-bottom:12px; } }
@media (max-height: 700px){ .lp-how .lp-head p{ display:none; } }
@media (max-height: 620px){ .lp-day-step{ padding-bottom:6px; } .lp-how-stage > .lp-wrap{ padding-top:12px; } }
.lp-day-dot{ position:absolute; left:-64px; top:0; width:44px; height:44px; border-radius:50%; display:grid; place-items:center; font-weight:800; font-size:15px; background:var(--surface); color:var(--ink-3); border:2px solid var(--line-2); cursor:pointer; z-index:1; transition:background .3s, color .3s, border-color .3s, transform .3s; }
.lp-day-step.on .lp-day-dot{ background:var(--ink); color:var(--lp-on-dark); border-color:var(--ink); }
.lp-day-text{ opacity:.38; transition:opacity .35s ease; }
.lp-day-step.on .lp-day-text{ opacity:1; }
.lp-day-time{ font-size:13px; font-weight:700; letter-spacing:.08em; color:var(--lp-accent-ink); text-transform:uppercase; }
.lp-day-text h3{ font-size:clamp(1.25rem, 1.8vw, 1.6rem); line-height:1.15; margin-top:6px; }
/* Only the active moment shows its description, so all four fit beside the screen. It opens
   to its real height (a 0fr → 1fr grid row), so the moments below move in step with it. */
.lp-day-more{ display:grid; grid-template-rows:0fr; opacity:0; transition:grid-template-rows .4s cubic-bezier(.2, .7, .2, 1), opacity .3s ease; }
.lp-day-step.on .lp-day-more{ grid-template-rows:1fr; opacity:1; }
.lp-day-more > p{ min-height:0; overflow:hidden; }
.lp-day-text p{ font-size:1.05rem; color:var(--ink-2); max-width:30em; padding-top:10px; }
.lp-day-inline{ display:none; }
/* Sized so that on shorter windows the heading and the screen fit in the pinned stage. */
.lp-day-panel{ justify-self:end; width:100%; max-width:max(380px, calc(127vh - 420px)); }
.lp-day-stack{ display:grid; }
.lp-day-img{ grid-area:1 / 1; opacity:0; transform:translateY(16px) scale(.985); transition:opacity .5s ease, transform .5s ease; }
.lp-day-img.on{ opacity:1; transform:none; }
.lp-day-caption{ margin-top:18px; font-weight:600; color:var(--ink-2); }
.lp-day-caption span{ color:var(--lp-accent-ink); margin-right:8px; }
.lp-screen{ border-radius:18px; overflow:hidden; border:1px solid var(--line-2); background:var(--surface); box-shadow:var(--shadow-3); }
.lp-screen img{ width:100%; aspect-ratio:16 / 10; object-fit:cover; object-position:top left; }

/* Devices — warm dark band, like the app's active sidebar item */
.lp-dark{ background:radial-gradient(70% 90% at 85% 10%, oklch(32% 0.05 50), transparent 60%), linear-gradient(160deg, var(--lp-dark), var(--lp-dark-2)); color:var(--lp-on-dark-2); }
.lp-dark h2{ color:var(--lp-on-dark); }
.lp-dark .lp-kicker{ color:var(--accent); }
.lp-devices{ display:grid; grid-template-columns:minmax(0, 0.85fr) minmax(0, 1.15fr); gap:72px; align-items:center; }
.lp-devices-copy p{ margin-top:20px; font-size:1.15rem; }
.lp-ticks{ list-style:none; padding:0; margin:28px 0 0; display:grid; gap:14px; font-weight:500; font-size:1.02rem; }
.lp-ticks li{ display:flex; gap:10px; align-items:flex-start; }
.lp-ticks svg{ flex-shrink:0; margin-top:4px; color:var(--accent); }
.lp-ticks.dark{ color:var(--ink); }
.lp-ticks.dark svg{ color:var(--ok); }
.lp-devices-visual{ position:relative; padding:0 8% 80px 0; }
.lp-dark .lp-screen{ border-color:oklch(100% 0 0 / .08); }
.lp-dev-phone{ position:absolute; width:27%; }
.lp-dev-phone.a{ right:0; bottom:0; }
.lp-dev-phone.b{ right:26%; bottom:-28px; }

/* Features */
.lp-features{ display:grid; grid-template-columns:repeat(3, minmax(0, 1fr)); gap:20px; }
.lp-feature{ background:var(--surface); border:1px solid var(--line); border-radius:var(--r-xl, 22px); padding:30px; box-shadow:var(--shadow-1); transition:transform .2s, box-shadow .2s; }
.lp-feature:hover{ transform:translateY(-3px); box-shadow:var(--shadow-2); }
.lp-feature h3{ font-size:1.3rem; margin-top:18px; letter-spacing:-0.02em; }
.lp-feature p{ margin-top:8px; color:var(--ink-2); font-size:15.5px; }
.lp-ficon{ width:44px; height:44px; border-radius:12px; display:grid; place-items:center; flex-shrink:0; background:var(--accent-soft); color:var(--lp-accent-ink); }
.lp-feature-wide{ grid-column:span 2; grid-row:span 2; display:grid; grid-template-columns:minmax(0, 1fr) minmax(0, 1.1fr); gap:28px; align-items:center; background:linear-gradient(140deg, var(--accent-soft), var(--surface) 72%); }
.lp-feature-wide h3{ font-size:1.9rem; }
.lp-feature-wide p{ font-size:16.5px; }
.lp-feature-wide img{ border-radius:14px; border:1px solid var(--line-2); box-shadow:var(--shadow-3); }

/* Pricing: a card per plan */
.lp-plans{ display:grid; grid-template-columns:repeat(3, minmax(0, 1fr)); gap:24px; align-items:stretch; max-width:1080px; margin:0 auto; }
.lp-plan{ display:flex; flex-direction:column; background:var(--surface); border:1.5px solid var(--line-2); border-radius:24px; padding:32px; box-shadow:var(--shadow-2); transition:border-color .2s, box-shadow .2s; }
.lp-plan:hover{ border-color:var(--ink-3); box-shadow:var(--shadow-3); }
.lp-plan.best{ border:2px solid var(--lp-primary); box-shadow:var(--shadow-3); }
.lp-plan-top{ display:flex; align-items:center; justify-content:space-between; gap:12px; min-height:30px; }
.lp-plan h3{ font-size:1.2rem; font-weight:700; letter-spacing:-0.01em; }
.lp-plan-badge{ font-size:12px; font-weight:700; letter-spacing:.08em; text-transform:uppercase; color:var(--lp-accent-ink); background:var(--lp-primary-soft); padding:6px 10px; border-radius:999px; white-space:nowrap; }
.lp-price-amount{ margin-top:22px; display:flex; align-items:baseline; color:var(--ink); font-size:clamp(2.5rem, 3.6vw, 3.1rem); font-weight:700; line-height:1; letter-spacing:-0.04em; font-variant-numeric:tabular-nums; }
.lp-price-amount .cur{ font-size:.58em; font-weight:600; color:var(--ink-2); margin-right:.06em; letter-spacing:0; }
.lp-price-amount .per{ margin-left:10px; font-size:1.05rem; font-weight:500; color:var(--ink-3); letter-spacing:0; }
.lp-plan-billed{ margin-top:10px; font-size:.95rem; color:var(--ink-3); }
.lp-plan-save{ align-self:flex-start; margin-top:16px; padding:6px 11px; border-radius:8px; font-size:.9rem; font-weight:600; color:oklch(45% 0.12 155); background:oklch(60% 0.13 155 / .12); font-variant-numeric:tabular-nums; }
.lp-plan-save.plain{ color:var(--ink-2); background:var(--surface-2); }
.lp-plan .lp-ticks{ flex:1; align-content:start; margin-top:24px; padding-top:24px; border-top:1px solid var(--line-2); gap:12px; font-size:.98rem; }
.lp-plan .lp-btn{ margin-top:28px; }

/* FAQ */
.lp-faq{ max-width:820px; margin:0 auto; }
.lp-faq details{ border-bottom:1px solid var(--line-2); }
.lp-faq summary{ list-style:none; display:flex; align-items:center; justify-content:space-between; gap:16px; padding:20px 0; cursor:pointer; font-weight:600; font-size:1.1rem; }
.lp-faq summary::-webkit-details-marker{ display:none; }
.lp-faq summary svg{ flex-shrink:0; color:var(--ink-3); transition:transform .2s; }
.lp-faq details[open] summary svg{ transform:rotate(180deg); }
.lp-faq details p{ padding:0 0 20px; color:var(--ink-2); font-size:1.02rem; }

/* Final CTA */
.lp-final{ padding:120px 0; background:radial-gradient(50% 80% at 50% 0%, oklch(34% 0.06 50), transparent 70%), var(--lp-dark); text-align:center; }
.lp-final-inner{ display:grid; justify-items:center; gap:18px; }
.lp-final h2{ color:var(--lp-on-dark); font-size:clamp(2.3rem, 5.4vw, 4.2rem); line-height:1.02; }
.lp-final p{ max-width:34em; font-size:1.15rem; color:var(--lp-on-dark-2); }
.lp-final .lp-btn{ margin-top:14px; }

/* Contact us — dark band with the form in a white card. */
.lp-contact{ text-align:left; scroll-margin-top:64px; }
.lp-contact-grid{ display:grid; grid-template-columns:minmax(0, 0.9fr) minmax(0, 1.1fr); gap:64px; align-items:center; }
.lp-contact-copy h2{ color:var(--lp-on-dark); font-size:clamp(2.1rem, 4.6vw, 3.6rem); line-height:1.04; margin-top:12px; }
.lp-contact-copy p{ margin-top:16px; max-width:30em; font-size:1.1rem; color:var(--lp-on-dark-2); }
.lp-contact .lp-kicker{ color:oklch(78% 0.12 60); }
.lp-contact .lp-ticks{ color:var(--lp-on-dark); }
.lp-form{ background:var(--surface); color:var(--ink); border-radius:24px; padding:32px; box-shadow:var(--shadow-3); text-align:left; }
.lp-form-grid{ display:grid; grid-template-columns:minmax(0, 1fr) minmax(0, 1fr); gap:16px 18px; margin-bottom:22px; }
.lp-field{ display:flex; flex-direction:column; gap:6px; min-width:0; border:0; padding:0; margin:0; }
.lp-field > span, .lp-field > label{ font-size:13px; font-weight:600; color:var(--ink-2); }
.lp-field i{ font-style:normal; font-weight:500; color:var(--ink-3); }
.lp-field input, .lp-select-btn, .lp-field textarea, .lp-tel{ width:100%; min-width:0; font:inherit; font-size:15px; color:var(--ink); background:var(--surface-2); border:1.5px solid transparent; border-radius:12px; padding:12px 14px; outline:none; transition:border-color .15s, background .15s; }
.lp-field textarea{ resize:vertical; min-height:84px; }
.lp-field input:focus, .lp-select-btn:focus, .lp-field textarea:focus, .lp-tel:focus-within{ border-color:var(--lp-primary); background:var(--surface); }
/* Fields show focus with their own border, not the page's keyboard-focus ring (which would also square their corners). */
.lp-root .lp-field :focus-visible{ outline:none; border-radius:12px; }
.lp-field input[aria-invalid="true"], .lp-tel:has(input[aria-invalid="true"]){ border-color:var(--danger, #c0392b); }
.lp-tel{ display:flex; align-items:center; gap:8px; padding:0 14px; }
.lp-tel em{ font-style:normal; font-weight:600; color:var(--ink-3); }
.lp-tel input{ border:0 !important; background:transparent !important; padding:12px 0; }
.lp-field small{ font-size:12.5px; color:var(--ink-3); }
.lp-email{ padding:0 6px 0 14px; }
.lp-email-btn{ flex-shrink:0; display:inline-flex; align-items:center; justify-content:center; min-width:92px; height:36px; font:inherit; font-size:13.5px; font-weight:600; color:var(--lp-accent-ink, var(--lp-primary)); background:var(--lp-primary-soft); border:0; border-radius:9px; padding:0 12px; cursor:pointer; }
.lp-email-btn:disabled{ opacity:.6; cursor:default; }
.lp-email-ok{ flex-shrink:0; display:inline-flex; align-items:center; gap:5px; padding-right:8px; font-size:13.5px; font-weight:600; color:oklch(50% 0.13 150); }
.lp-code{ display:flex; flex-direction:column; gap:6px; margin-top:8px; }
.lp-code > label{ font-size:13px; font-weight:600; color:var(--ink-2); }
.lp-code-row{ display:flex; gap:10px; }
.lp-code-row input{ flex:1; letter-spacing:.32em; font-variant-numeric:tabular-nums; }
.lp-code-row .lp-btn{ flex-shrink:0; }
.lp-link-btn{ font:inherit; font-weight:600; color:var(--lp-accent-ink, var(--lp-primary)); background:none; border:0; padding:0; cursor:pointer; text-decoration:underline; text-underline-offset:2px; }
.lp-dev-code{ color:var(--ink-2) !important; }
.lp-select{ position:relative; }
.lp-select-btn{ display:flex; align-items:center; justify-content:space-between; gap:10px; text-align:left; cursor:pointer; }
.lp-select-btn:hover{ border-color:var(--line-2); }
.lp-select-btn > span{ overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.lp-select-btn .lp-select-ph{ color:var(--ink-3); }
.lp-select-btn svg{ flex-shrink:0; color:var(--ink-3); transition:transform .15s; }
.lp-select.open .lp-select-btn svg{ transform:rotate(180deg); color:var(--lp-primary); }
.lp-select-list{ position:absolute; z-index:30; left:0; right:0; top:calc(100% + 6px); max-height:224px; overflow-y:auto; overscroll-behavior:contain; margin:0; padding:6px; list-style:none; background:var(--surface); border:1px solid var(--line-2); border-radius:14px; box-shadow:var(--shadow-3); animation:lpMenuIn .14s ease-out; }
.lp-select.up .lp-select-list{ top:auto; bottom:calc(100% + 6px); animation-name:lpMenuUp; }
.lp-select-opt{ display:flex; align-items:center; justify-content:space-between; gap:10px; min-height:38px; padding:8px 12px; border-radius:9px; font-size:15px; line-height:1.35; color:var(--ink); cursor:pointer; }
.lp-select-opt.active{ background:var(--surface-2); }
.lp-select-opt[aria-selected="true"]{ color:var(--lp-accent-ink); font-weight:600; }
.lp-select-opt[aria-selected="true"].active{ background:var(--lp-primary-soft); }
.lp-select-opt svg{ flex-shrink:0; }
@keyframes lpMenuIn{ from{ opacity:0; transform:translateY(-4px); } to{ opacity:1; transform:none; } }
@keyframes lpMenuUp{ from{ opacity:0; transform:translateY(4px); } to{ opacity:1; transform:none; } }
.lp-form-err, .lp-field > .lp-form-err{ font-size:12.5px; font-weight:600; color:var(--danger, #c0392b); } /* beats the field label rule */
.lp-form-failed{ margin-bottom:12px; }
.lp-span-2{ grid-column:1 / -1; }
.lp-hp{ position:absolute; left:-10000px; width:1px; height:1px; overflow:hidden; }
.lp-form p{ max-width:none; }
.lp-form p.lp-form-note{ margin-top:12px; font-size:12.5px; color:var(--ink-3); text-align:center; }
.lp-form p.lp-form-err{ font-size:12.5px; color:var(--danger, #c0392b); }
.lp-form .lp-btn{ margin-top:0; }
.lp-form .lp-btn:disabled{ opacity:.7; cursor:default; }
.lp-spin{ animation:lpSpin 1s linear infinite; }
@keyframes lpSpin{ to{ transform:rotate(360deg); } }
.lp-form-done{ display:grid; justify-items:center; text-align:center; gap:10px; padding:48px 32px; }
.lp-form-done-icon{ color:var(--ok, #2e7d32); }
.lp-form-done h3{ font-size:1.6rem; }
.lp-form-done p{ color:var(--ink-2); max-width:26em; }
.lp-form-ref{ font-size:14px; }

/* Footer */
.lp-footer{ padding:56px 0 calc(32px + env(safe-area-inset-bottom, 0px)); border-top:1px solid var(--line); background:var(--bg); }
.lp-footer-inner{ display:grid; grid-template-columns:minmax(0, 1.8fr) repeat(3, minmax(0, 1fr)); gap:40px 56px; align-items:start; }
.lp-footer-brand p{ margin-top:14px; color:var(--ink-2); font-size:15px; line-height:1.55; max-width:22em; }
.lp-footer-head{ margin:4px 0 16px; font-size:12px; font-weight:700; letter-spacing:.09em; text-transform:uppercase; color:var(--ink-3); }
.lp-footer-col ul{ list-style:none; padding:0; margin:0; display:grid; gap:12px; }
.lp-footer-col a{ color:var(--ink-2); font-size:15px; transition:color .15s; }
.lp-footer-col a:hover{ color:var(--ink); }
.lp-footer-col a.lp-footer-cta{ display:inline-flex; align-items:center; gap:8px; font-weight:600; color:var(--lp-primary); }
.lp-footer-col a.lp-footer-cta:hover{ color:var(--lp-primary-hover); }
.lp-footer-base{ margin-top:48px; display:flex; flex-wrap:wrap; justify-content:space-between; gap:8px 24px; font-size:14px; color:var(--ink-3); }
/* The rule spans the text column only, not the wrap's side padding. */
.lp-footer-base::before{ content:''; flex:0 0 100%; border-top:1px solid var(--line); margin-bottom:14px; }

/* Phone CTA bar */
.lp-mbar{ display:none; }

/* Reveal (only after JS has run; see the effect in LandingPage) */
@media (prefers-reduced-motion: no-preference){
  .lp-js [data-reveal]{ opacity:0; transform:translateY(22px); transition:opacity .6s ease, transform .6s ease; }
  .lp-js [data-reveal].lp-in{ opacity:1; transform:none; }
}
@media (prefers-reduced-motion: reduce){
  .lp-root *, .lp-root *::before, .lp-root *::after{ animation:none !important; transition:none !important; }
}

@keyframes lpPulse{ 0%{ box-shadow:0 0 0 0 oklch(55% 0.15 40 / .5); } 100%{ box-shadow:0 0 0 7px oklch(55% 0.15 40 / 0); } }
@keyframes lpWave{ 0%,100%{ height:5px; } 50%{ height:20px; } }
@keyframes lpChip{ from{ opacity:0; transform:translateY(4px); } to{ opacity:1; transform:none; } }

/* ── Tablet ── */
@media (max-width: 1024px){
  .lp-contact-grid{ grid-template-columns:minmax(0, 1fr); gap:40px; }
  .lp-nav-links{ display:none; }
  .lp-menu-btn{ display:inline-flex; }
  .lp-menu{ display:grid; gap:4px; padding:8px max(24px, env(safe-area-inset-right, 0px)) 20px max(24px, env(safe-area-inset-left, 0px)); border-top:1px solid var(--line); background:var(--bg); }
  .lp-menu[hidden]{ display:none; }
  .lp-menu a:not(.lp-btn){ padding:13px 4px; font-weight:600; font-size:16px; border-bottom:1px solid var(--line); }
  .lp-menu .lp-btn{ margin-top:14px; }
  .lp-section{ padding:96px 0; }
  .lp-hero-grid{ grid-template-columns:minmax(0, 1fr); gap:56px; min-height:0; }
  .lp-hero-copy{ justify-items:center; text-align:center; max-width:760px; margin:0 auto; }
  .lp-hero-actions,.lp-proof{ justify-content:center; }
  .lp-proof{ text-align:left; }
  .lp-stage{ max-width:820px; margin:0 auto 80px; width:100%; }
  .lp-voice{ left:0; width:min(400px, 60%); }
  /* Day: no sticky panel; each step carries its own screenshot. */
  .lp-how-track{ height:auto; }
  .lp-how-stage{ position:static; height:auto; }
  .lp-how-stage > .lp-wrap{ padding-top:0; }
  .lp-day{ grid-template-columns:minmax(0, 1fr); }
  .lp-day-panel{ display:none; }
  .lp-day-step,.lp-day-step:last-child{ padding:0 0 56px; }
  .lp-day-step::before{ display:none; }
  .lp-day-steps::before,.lp-day-steps::after{ content:''; position:absolute; left:21px; top:24px; width:2px; border-radius:2px; }
  .lp-day-steps::before{ bottom:24px; background:var(--line-2); }
  .lp-day-steps::after{ height:calc((100% - 48px) * var(--lp-progress, 25%) / 100%); max-height:calc(100% - 48px); background:var(--accent); transition:height .4s ease; }
  .lp-day-text{ opacity:1; }
  .lp-day-text h3{ font-size:clamp(1.5rem, 2.4vw, 2rem); margin-top:8px; }
  .lp-day-more{ grid-template-rows:1fr; opacity:1; transition:none; }
  .lp-day-text p{ font-size:1.08rem; padding-top:12px; }
  .lp-day-inline{ display:block; margin-top:22px; }
  .lp-devices{ grid-template-columns:minmax(0, 1fr); gap:48px; }
  .lp-features{ grid-template-columns:repeat(2, minmax(0, 1fr)); }
  .lp-plans{ gap:16px; }
  .lp-plan{ padding:26px; }
  .lp-strip-row{ grid-template-columns:repeat(2, minmax(0, 1fr)); }
}

/* The plan cards, one under another before three get cramped. */
@media (max-width: 860px){
  .lp-plans{ grid-template-columns:minmax(0, 1fr); max-width:480px; }
}

/* ── Phone ── */
@media (max-width: 640px){
  .lp-root{ font-size:15.5px; }
  .lp-wrap{ padding-left:max(18px, env(safe-area-inset-left, 0px)); padding-right:max(18px, env(safe-area-inset-right, 0px)); }
  .lp-hide-sm{ display:none !important; }
  .lp-nav-inner{ height:62px; gap:12px; }
  .lp-nav-cta{ gap:12px; }
  .lp-hero{ padding:48px 0 64px; }
  .lp-hero h1{ margin-top:22px; font-size:clamp(2.7rem, 13vw, 3.6rem); }
  .lp-hero-actions{ width:100%; }
  .lp-hero-actions .lp-btn{ width:100%; }
  .lp-proof{ grid-template-columns:minmax(0, 1fr); justify-content:start; justify-self:stretch; gap:10px; }
  /* Phone hero: the wide desktop shot is unreadable here, so lead with the phone screen. */
  .lp-stage{ margin-top:48px; }
  .lp-stage-screen{ display:none; }
  .lp-stage-phone{ display:block; position:relative; width:68%; margin:0 auto; }
  .lp-voice{ position:relative; left:auto; bottom:auto; width:100%; margin-top:-72px; }
  .lp-voice{ position:relative; left:auto; bottom:auto; width:100%; order:-1; }
  .lp-section{ padding:80px 0; scroll-margin-top:62px; }
  .lp-head{ margin-bottom:40px; text-align:left; }
  .lp-day-steps{ padding-left:52px; }
  .lp-day-steps::before,.lp-day-steps::after{ left:17px; }
  .lp-day-dot{ left:-52px; width:36px; height:36px; font-size:14px; }
  .lp-devices-visual{ padding:0 0 64px; }
  .lp-dev-phone{ width:34%; }
  .lp-dev-phone.b{ right:30%; }
  .lp-features{ grid-template-columns:minmax(0, 1fr); }
  .lp-feature{ padding:24px; }
  .lp-feature-wide{ grid-column:auto; grid-row:auto; grid-template-columns:minmax(0, 1fr); }
  .lp-strip-row{ grid-template-columns:minmax(0, 1fr); gap:14px; }
  .lp-final{ padding:80px 0; text-align:left; }
  .lp-final-inner{ justify-items:start; }
  .lp-final .lp-btn{ width:100%; }
  .lp-form{ padding:22px; border-radius:20px; }
  .lp-form-grid{ grid-template-columns:minmax(0, 1fr); }
  .lp-footer{ padding-bottom:calc(100px + env(safe-area-inset-bottom, 0px)); }
  .lp-footer-inner{ grid-template-columns:repeat(2, minmax(0, 1fr)); gap:32px 24px; }
  .lp-footer-brand{ grid-column:1 / -1; }
  .lp-mbar{ display:block; position:fixed; left:0; right:0; bottom:0; z-index:45; padding:10px max(16px, env(safe-area-inset-right, 0px)) calc(10px + env(safe-area-inset-bottom, 0px)) max(16px, env(safe-area-inset-left, 0px)); background:oklch(98.5% 0.006 75 / .97); border-top:1px solid var(--line); transform:translateY(110%); transition:transform .25s ease; }
  .lp-mbar.show{ transform:none; }
}
`;
