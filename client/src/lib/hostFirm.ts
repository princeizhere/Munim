import type { FirmAccess, FirmStatus, User } from '../types';
import {
  adminUrl, appUrl, firmLabelOf, firmUrl, hostInfo, isFirmHost, isMultiHost, localPath, safeNext, signInUrl,
} from './hosts';
import { handoffStartPath } from './handoff';
import { APP_HOST_PAGES, PERMISSIONS, firmLandingPath, safePathAfterSwitch } from './permissions';

/**
 * The signed-in person's firms when each firm has its own web address
 * (lib/hosts.ts): which firm this address means for them, which firms they can
 * open, and where to go after signing in. On one host these aren't used, except
 * normalizeProfile, which then changes nothing.
 */

const STATUS_LABEL: Partial<Record<FirmStatus, string>> = {
  PENDING: 'Waiting for approval',
  UNPAID: 'Waiting for payment',
  REJECTED: 'Rejected',
  NOT_STARTED: 'Not started',
  SUSPENDED: 'Suspended',
  PLAN_EXPIRED: 'Plan expired',
};

/** Can be opened (a Plan Expired firm can't: everything in it is blocked until it's renewed). */
export function canEnter(f: FirmAccess): boolean {
  return f.open;
}

/** Can be opened on its own address: it can be entered, and it has a web address. */
export function isOpenable(f: FirmAccess): boolean {
  return canEnter(f) && !!f.subdomain;
}

/** Why a firm can't be opened right now (its status), as a short badge. */
export function firmStatusLabel(status: FirmStatus): string {
  return STATUS_LABEL[status] ?? 'Unavailable';
}

/** Why a firm can't be opened on its own address, as a short badge: no web address yet, or its status. */
export function notOpenableLabel(f: FirmAccess): string {
  return f.subdomain ? firmStatusLabel(f.status) : 'Being set up';
}

/** The person's firm at this firm address; null on other addresses, or when it isn't one of theirs. */
export function hostFirmOf(user: User | null): FirmAccess | null {
  const subdomain = hostInfo().subdomain;
  if (!user || !subdomain || !isFirmHost()) return null;
  return user.firms?.find((f) => f.subdomain === subdomain) ?? null;
}

/**
 * The profile as this page uses it. With an address per firm, a firm's address
 * works only in that firm, and the app, admin and marketing addresses in none,
 * so any other firm the server answered with is dropped. On one host it's the
 * profile as is.
 */
export function normalizeProfile(me: User): User {
  if (!isMultiHost() || !me.selectedFirm) return me;
  const hostFirm = hostFirmOf(me);
  return hostFirm && canEnter(hostFirm) && me.selectedFirm.id === hostFirm.id ? me : { ...me, selectedFirm: null };
}

/** The firm requests from this page go for (multi-host mode): this address's firm, or none. */
export function hostPin(me: User): number | null {
  return hostFirmOf(me)?.id ?? null;
}

/** The firm to open without asking: the only one that can be opened, else the last one opened if it still can be. */
export function defaultFirm(user: User): FirmAccess | null {
  const openable = (user.firms ?? []).filter(isOpenable);
  if (openable.length === 1) return openable[0];
  return openable.find((f) => f.id === user.lastShopId) ?? null;
}

/**
 * The page to open on another firm's address so the person stays in the same
 * section, when their role there may open it; otherwise that firm's start page.
 * Staff lives on the app's address, so they don't carry over.
 */
export function keepSectionPath(path: string, target: FirmAccess, user: User | null): string {
  const can = (p: string) => target.permissions.includes(p) || !!user?.accountPermissions?.includes(p);
  const section = safePathAfterSwitch(path, can);
  return section && !APP_HOST_PAGES.includes(section) ? section : firmStartPath(target, user);
}

/**
 * A firm's start page for this person on its own address: the first page their role there
 * opens (Billing, Bills, …). Never `/`: there a visitor who isn't signed in on that address
 * yet (everyone arriving from another address) is sent to the firm's online catalogue when it's on,
 * instead of being signed in through the hand-over.
 */
export function firmStartPath(target: FirmAccess, user: User | null): string {
  return firmLandingPath((p) => target.permissions.includes(p) || !!user?.accountPermissions?.includes(p));
}

/** A full page load to another address (`href`), or a path in this app. */
export type Destination = { href: string } | { path: string };

/**
 * The page `next` asks for, if this person goes there after signing in, else null.
 * A path on this address, and the app's or the marketing site's pages, always. A
 * firm's page only in a firm of theirs (its `/` is their start page there, never the
 * catalogue visitors get); the admin console only for the platform admin. Anywhere
 * else they go where they'd go without a `next`.
 */
function nextFor(user: User, next: string): string | null {
  if (next.startsWith('/')) return next;
  const url = new URL(next);
  const label = firmLabelOf(url.hostname);
  if (label) {
    const firm = user.firms?.find((f) => f.subdomain === label);
    if (!firm) return null;
    return url.pathname === '/' && !url.search && !url.hash ? url.origin + firmStartPath(firm, user) : next;
  }
  if (url.hostname.toLowerCase().replace(/\.$/, '') === `admin.${hostInfo().baseDomain}`) {
    return user.accountPermissions?.includes(PERMISSIONS.PLATFORM_ADMIN) ? next : null;
  }
  return next;
}

/**
 * Where to go once signed in (multi-host mode), worked out from the fresh, normalized
 * profile: the page `next` asks for when it's for this person (nextFor), else the
 * platform admin's console, this firm's start page, the only or last firm's, or the
 * firm chooser (on the app's address). A firm's, the app's or the admin console's page
 * that sent its hand-over `state` along is reached through the hand-over (started on
 * the base address) when the sign-in cookie isn't shared.
 */
export function postLoginDestination(user: User, next: string | null, state: string | null = null): Destination {
  const safe = safeNext(next);
  const target = safe && nextFor(user, safe);
  if (target) {
    const here = localPath(target);
    if (here) return { path: here };
    const start = handoffStartPath(target, state);
    if (start) return hostInfo().kind === 'APEX' ? { path: start } : { href: signInUrl(start) };
    return { href: target };
  }

  const kind = hostInfo().kind;
  if (user.accountPermissions?.includes(PERMISSIONS.PLATFORM_ADMIN)) {
    return kind === 'ADMIN' ? { path: '/admin' } : { href: adminUrl('/admin') };
  }
  const hostFirm = hostFirmOf(user);
  if (hostFirm && canEnter(hostFirm)) {
    const perms = new Set([...(user.accountPermissions ?? []), ...hostFirm.permissions]);
    return { path: firmLandingPath((p) => perms.has(p)) };
  }
  const firm = defaultFirm(user);
  if (firm) return { href: firmUrl(firm.subdomain, firmStartPath(firm, user)) };
  return kind === 'APP' ? { path: '/' } : { href: appUrl('/') };
}

/*
 * Staff lives on the app's own address, but it keeps the look of
 * the firm the person came from: the same sidebar and the same firm in the top
 * bar, so moving there doesn't feel like leaving the firm. The firm travels as
 * `?firm=<subdomain>` and is kept per tab. A tab that didn't come from a firm
 * (a typed address, the firm chooser) shows the account menu instead.
 */
const CONTEXT_KEY = 'munim:context-firm';

/**
 * On the app's address: keeps `?firm=` for this tab and drops it from the address
 * bar. Called once the address is known and before the router reads the location
 * (HostGate), so no route, redirect or `next=` ever sees the parameter.
 */
export function captureContextFirm(): void {
  if (!isMultiHost() || hostInfo().kind !== 'APP') return;
  const url = new URL(window.location.href);
  const sub = url.searchParams.get('firm');
  if (sub === null) return;
  if (sub.length <= 40 && /^[a-z0-9]+(-[a-z0-9]+)*$/.test(sub)) {
    try { sessionStorage.setItem(CONTEXT_KEY, sub); } catch { /* storage blocked: the account menu shows instead */ }
  }
  url.searchParams.delete('firm');
  window.history.replaceState(window.history.state, '', url.pathname + url.search + url.hash);
}

/** The web address of the firm this tab came from on the app's address (its `?firm=`), or null. */
export function contextFirmSubdomain(): string | null {
  if (!isMultiHost() || hostInfo().kind !== 'APP') return null;
  try {
    return sessionStorage.getItem(CONTEXT_KEY);
  } catch {
    return null; // storage blocked
  }
}

/**
 * The firm whose look the app's address borrows: the one this tab really came
 * from, while the person can still open it. Null otherwise (never the last or
 * only firm), so the app's address shows its account menu and "Choose a firm".
 */
export function contextFirm(user: User | null): FirmAccess | null {
  const sub = user ? contextFirmSubdomain() : null;
  if (!user || !sub) return null;
  return (user.firms ?? []).filter(isOpenable).find((f) => f.subdomain === sub) ?? null;
}

/** A link to one of the app's own pages; from a firm's address it carries this firm along. */
export function appUrlFromHere(path: string): string {
  const sub = isFirmHost() ? hostInfo().subdomain : null;
  if (!sub) return appUrl(path);
  const hashAt = path.indexOf('#');
  const main = hashAt < 0 ? path : path.slice(0, hashAt);
  const hash = hashAt < 0 ? '' : path.slice(hashAt);
  return appUrl(`${main}${main.includes('?') ? '&' : '?'}firm=${encodeURIComponent(sub)}${hash}`);
}
