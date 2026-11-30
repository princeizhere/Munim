/**
 * Which of the app's addresses this page is on, and links between them.
 *
 * Every firm works at its own web address, `<subdomain>.<base domain>`. The
 * marketing site and the sign-in (`/login`) are on the base domain itself, the
 * firm chooser and the owner's account pages on `app.`, the platform admin
 * console on `admin.`. The server decides
 * what this host is (GET /public/host); components/HostGate.tsx loads it before
 * anything else renders and keeps it here.
 *
 * Without a base domain (or on an address outside it, like an IP or a load
 * balancer's name) the app runs on one host, exactly as before: every link
 * below is then a plain path on this page's own origin.
 */

export type HostKind = 'OFF' | 'APEX' | 'WWW' | 'APP' | 'ADMIN' | 'API' | 'FIRM' | 'UNKNOWN' | 'FOREIGN';

/** A firm's public face on its own address. Only firms that have been reviewed have one. */
export interface HostFirm {
  name: string;
  logoUrl: string | null;
}

export interface HostInfo {
  /** False when no base domain is configured. */
  enabled: boolean;
  baseDomain: string | null;
  kind: HostKind;
  /** This address's firm label, for FIRM. */
  subdomain: string | null;
  firm: HostFirm | null;
  /**
   * The sign-in cookie covers this address and the base address, where everyone
   * signs in (it's shared on the base domain). When it doesn't, as on
   * `*.localhost` in development, firm, app and admin addresses take their
   * sign-in over from the base address (lib/handoff.ts). True when an older
   * server doesn't say.
   */
  sharedSignIn: boolean;
  /**
   * FIRM: the firm's online catalogue answers (it's on and the firm is open), so
   * `/` shows it to visitors who aren't signed in. False elsewhere, and when an
   * older server doesn't say.
   */
  catalogueEnabled: boolean;
}

const KINDS: HostKind[] = ['OFF', 'APEX', 'WWW', 'APP', 'ADMIN', 'API', 'FIRM', 'UNKNOWN', 'FOREIGN'];
/** Kinds that keep the one-host behaviour even when a base domain is set. */
const SINGLE_HOST_KINDS: HostKind[] = ['OFF', 'FOREIGN', 'API'];
/** Kinds that take their sign-in over from the base address when the cookie isn't shared. */
const HANDOFF_KINDS: HostKind[] = ['FIRM', 'APP', 'ADMIN'];

const OFF: HostInfo = {
  enabled: false, baseDomain: null, kind: 'OFF', subdomain: null, firm: null, sharedSignIn: true,
  catalogueEnabled: false,
};

/** Kept per origin (localStorage is per origin), so the next visit can render straight away. */
const CACHE_KEY = 'munim:host';

let current: HostInfo = OFF;
const listeners = new Set<() => void>();

export function setHostInfo(info: HostInfo): void {
  current = info;
  listeners.forEach((listener) => listener());
}

/** This page's host. OFF (one host) until HostGate has set it. */
export function hostInfo(): HostInfo {
  return current;
}

/** Called whenever the host info is set again (e.g. the firm's name or logo changed), and when it's confirmed. */
export function subscribeHostInfo(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

/*
 * A cached answer renders straight away but can be out of date: the firm was
 * closed (or, before it started, given another name), or the server's domain changed. So the page never acts on
 * it alone: moves to another address that the page makes by itself, and pages
 * saying "no access", wait until HostGate has confirmed the answer in use for
 * this page load (the server agreed, or couldn't be asked).
 */
let confirmed = false;
const onConfirmed: Array<() => void> = [];

/** HostGate: the answer in use is final for this page load. */
export function confirmHostInfo(): void {
  if (confirmed) return;
  confirmed = true;
  onConfirmed.splice(0).forEach((resolve) => resolve());
  listeners.forEach((listener) => listener());
}

/** The answer in use is final for this page load (see confirmHostInfo). */
export function hostConfirmed(): boolean {
  return confirmed;
}

/** Resolves once the answer in use is final for this page load. */
export function hostInfoConfirmed(): Promise<void> {
  return confirmed ? Promise.resolve() : new Promise((resolve) => { onConfirmed.push(resolve); });
}

/** Set once this page has started a full page load to another address. */
let leaving = false;

/**
 * A full page load to another of the app's addresses. Every move between
 * addresses goes through here, and the first one wins: two parts of the page
 * that decide the same move (the sign-in form, and its route seeing the new
 * profile) start one page load, not two where the second cancels the first.
 * Whether this call started it (false: another move already had).
 */
export function leaveTo(href: string, { replace = false }: { replace?: boolean } = {}): boolean {
  if (leaving) return false;
  leaving = true;
  window.addEventListener('pageshow', cameBack);
  if (replace) window.location.replace(href);
  else window.location.assign(href);
  return true;
}

/** Back on this page from the browser's back/forward cache: it may leave again. */
function cameBack(e: PageTransitionEvent) {
  if (e.persisted) leaving = false;
}

/**
 * leaveTo for a move the page makes by itself, once the answer in use is
 * confirmed. Returns a cancel function (for an effect's cleanup).
 */
export function leaveWhenConfirmed(href: string, options?: { replace?: boolean }): () => void {
  let live = true;
  hostInfoConfirmed().then(() => {
    if (live) leaveTo(href, options);
  });
  return () => {
    live = false;
  };
}

/** Each firm on its own address. False = one host, the firm chosen per tab (today's behaviour). */
export function isMultiHost(): boolean {
  return isMultiHostInfo(current);
}

/** isMultiHost for a host answer that isn't applied yet. */
export function isMultiHostInfo(info: HostInfo): boolean {
  return info.enabled && !SINGLE_HOST_KINDS.includes(info.kind);
}

/** This page is a firm's own address. */
export function isFirmHost(): boolean {
  return isMultiHost() && current.kind === 'FIRM';
}

/**
 * Signing in here goes through the base address, which hands its session over
 * (lib/handoff.ts): a firm's, the app's or the admin console's address that the
 * sign-in cookie doesn't reach. Never with a shared cookie or on one host.
 */
export function needsHandoff(): boolean {
  return needsHandoffInfo(current);
}

/** needsHandoff for a host answer that isn't applied yet. */
export function needsHandoffInfo(info: HostInfo): boolean {
  return isMultiHostInfo(info) && !info.sharedSignIn && HANDOFF_KINDS.includes(info.kind);
}

/** The origin of one of the app's addresses: `label.<base domain>`, or the base domain itself for null. */
export function hostOrigin(label: string | null): string {
  return originFor(current, label);
}

function originFor(info: HostInfo, label: string | null): string {
  const { protocol, port, origin } = window.location;
  if (!info.baseDomain) return origin;
  return `${protocol}//${label ? label + '.' : ''}${info.baseDomain}${port ? ':' + port : ''}`;
}

/** A page on another address in multi-host mode; on one host, the path on this origin. */
function on(label: string | null, path: string): string {
  return isMultiHost() ? hostOrigin(label) + path : path;
}

/** The firm chooser and the owner's account pages (Staff). */
export function appUrl(path = '/'): string {
  return on('app', path);
}

/** The sign-in page (`/login`) and password links: on the base address, for everyone. */
export function signInUrl(path = '/login'): string {
  return on(null, path);
}

export function adminUrl(path = '/admin'): string {
  return on('admin', path);
}

/** The marketing site (landing page and Contact us). */
export function marketingUrl(path = '/'): string {
  return on(null, path);
}

/** A page on a firm's own address. A firm without one opens nowhere yet: the app's firm chooser instead (never the marketing site). */
export function firmUrl(subdomain: string | null | undefined, path = '/'): string {
  return subdomain ? on(subdomain, path) : appUrl('/');
}

/** What people see and type: `giriraj-agency.xyz.com` (just the name while no domain is set). */
export function webAddress(subdomain: string): string {
  return current.baseDomain ? `${subdomain}.${current.baseDomain}` : subdomain;
}

/** One of the app's own addresses (the base domain or any name under it). */
export function isOwnHostname(hostname: string): boolean {
  const base = current.baseDomain;
  if (!base) return false;
  const name = hostname.toLowerCase().replace(/\.$/, '');
  return name === base || name.endsWith('.' + base);
}

/** The app's own names under the base domain (as the server's FirmHostResolver); any other single name may be a firm's. */
const OWN_LABELS = ['www', 'app', 'admin', 'api'];

/** The name of a firm's address (`giriraj-agency` in `giriraj-agency.xyz.com`), or null for any other address. */
export function firmLabelOf(hostname: string): string | null {
  const base = current.baseDomain;
  const name = hostname.toLowerCase().replace(/\.$/, '');
  if (!base || !name.endsWith('.' + base)) return null;
  const label = name.slice(0, -base.length - 1);
  return label.includes('.') || OWN_LABELS.includes(label) ? null : label;
}

/**
 * A `next` address that's safe to go to after signing in, else null: a path on
 * this origin, or (with an address per firm) a link to one of the app's own
 * addresses. Never another site, and never a `//host` or `/\host` path, which
 * browsers read as another site.
 */
export function safeNext(next: string | null): string | null {
  if (!next) return null;
  for (let i = 0; i < next.length; i++) {
    const code = next.charCodeAt(i);
    if (code < 0x20 || code === 0x7f) return null;
  }
  if (next.startsWith('/')) return next.startsWith('//') || next.startsWith('/\\') ? null : next;
  if (!isMultiHost()) return null;
  try {
    const url = new URL(next);
    return (url.protocol === 'http:' || url.protocol === 'https:') && isOwnHostname(url.hostname) ? next : null;
  } catch {
    return null;
  }
}

/** The in-app path for a link to this page's own origin (relative or absolute), else null. */
export function localPath(url: string): string | null {
  if (url.startsWith('/') && !url.startsWith('//')) return url;
  try {
    const parsed = new URL(url);
    return parsed.origin === window.location.origin ? parsed.pathname + parsed.search + parsed.hash : null;
  } catch {
    return null;
  }
}

function isHostInfo(value: unknown): value is HostInfo {
  if (!value || typeof value !== 'object') return false;
  const v = value as Record<string, unknown>;
  const text = (x: unknown) => x === null || typeof x === 'string';
  const firm = v.firm as Record<string, unknown> | null | undefined;
  return typeof v.enabled === 'boolean'
    && KINDS.includes(v.kind as HostKind)
    && text(v.baseDomain) && text(v.subdomain)
    && (firm === null || (!!firm && typeof firm === 'object' && typeof firm.name === 'string' && text(firm.logoUrl)))
    && (v.sharedSignIn === undefined || typeof v.sharedSignIn === 'boolean')
    && (v.catalogueEnabled === undefined || typeof v.catalogueEnabled === 'boolean');
}

/** The server's answer, if it is one (an older server or a proxy may send something else). */
export function asHostInfo(value: unknown): HostInfo | null {
  if (!isHostInfo(value)) return null;
  // An older server (or an answer cached from one) doesn't say: sign-in shared, so no
  // hand-over runs, and no catalogue, so `/` stays as it was.
  return {
    ...value,
    sharedSignIn: typeof value.sharedSignIn === 'boolean' ? value.sharedSignIn : true,
    catalogueEnabled: value.catalogueEnabled === true,
  };
}

/** What this origin was last time, if known. */
export function cachedHostInfo(): HostInfo | null {
  try {
    const raw = localStorage.getItem(CACHE_KEY);
    return raw ? asHostInfo(JSON.parse(raw)) : null;
  } catch {
    return null;
  }
}

export function cacheHostInfo(info: HostInfo): void {
  try {
    localStorage.setItem(CACHE_KEY, JSON.stringify(info));
  } catch {
    // storage unavailable — the next visit just asks the server first
  }
}

/** Forgets what this origin was, so the next load asks the server (the address changed or went away). */
export function forgetHostInfo(): void {
  try {
    localStorage.removeItem(CACHE_KEY);
  } catch {
    // ignore
  }
}
