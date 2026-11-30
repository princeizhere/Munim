import {
  hostInfo, hostInfoConfirmed, isMultiHost, isOwnHostname, leaveTo, leaveWhenConfirmed, localPath, needsHandoff,
  safeNext, signInUrl,
} from './hosts';

/**
 * Signing in once for every address. There's one sign-in page, on the base
 * address (`<base>/login`): a firm's address and the app's have none of their own.
 *
 * A firm's (or the app's) address without a session sends the browser to the
 * sign-in (`<base>/login?next=<this page's full address>`, leaveForSignIn). When
 * the sign-in cookie is shared (lib/hosts.ts needsHandoff is false; production),
 * signing in there is enough: the browser just goes back. When it can't be shared
 * (e.g. `*.localhost` in development), it's handed over:
 * - the address that asked adds a `state` to the sign-in address (the start);
 * - signed in on the base address, the app gets a one-time code from the server
 *   for the address that asked (`/auth/handoff?return=…&state=…`) and goes back
 *   with it (`/auth/handoff#code=…&state=…&next=…`, the finish), where the code is
 *   exchanged for that address's own session.
 * The code travels in the fragment, so it never reaches a server log or a Referer
 * header; `state` ties the way back to this tab's own start, so a code in a link
 * someone else made is never used. pages/hosts/HandoffPage.tsx is both ends. The
 * admin console's address starts at `/auth/handoff` itself (leaveForHandoff).
 *
 * Kept in sessionStorage, per tab and address:
 * - the state this tab started with, for 5 minutes;
 * - "failed": a hand-over didn't sign in, so this address stops sending the
 *   browser round (a firm's says so; the admin console's shows its own sign-in);
 * - "done": when a hand-over last signed in here, so one that doesn't stick
 *   (the browser refused the cookie) can't send the browser round in a loop;
 * - "sent": when this address last went to the sign-in with a shared cookie,
 *   for the same reason.
 * They go when the person signs in (any way) or out here (AuthContext).
 */

const STATE_KEY = 'munim:handoff-state';
const FAILED_KEY = 'munim:handoff-failed';
const DONE_KEY = 'munim:handoff-done';
const SENT_KEY = 'munim:sign-in-sent';
/** How long a hand-over may take, signing in on the base address included. */
const STATE_TTL_MS = 5 * 60 * 1000;
/** Signed out again this soon after a hand-over signed in: the session didn't stick, so no new one. */
const DONE_GUARD_MS = 30 * 1000;
/** Signed out again this soon after going to the sign-in (shared cookie): the sign-in didn't reach this address. */
const SENT_GUARD_MS = 10 * 1000;
const STATE_PATTERN = /^[0-9a-f]{32}$/;

/** A state as this app makes them: 16 random bytes, hex. */
export function isHandoffState(value: string | null): value is string {
  return !!value && STATE_PATTERN.test(value);
}

/** A new state for a hand-over this tab starts, stored to check the way back against. */
export function createHandoffState(now = Date.now()): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  const state = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
  try {
    sessionStorage.setItem(STATE_KEY, JSON.stringify({ state, at: now }));
  } catch {
    // storage unavailable — the way back won't match, and this address shows its own sign-in
  }
  return state;
}

/** Whether `state` is the one this tab stored, less than 5 minutes ago. The stored one is used up either way. */
export function checkHandoffState(state: string | null, now = Date.now()): boolean {
  let stored: { state?: unknown; at?: unknown } | null;
  try {
    const raw = sessionStorage.getItem(STATE_KEY);
    sessionStorage.removeItem(STATE_KEY);
    stored = raw ? JSON.parse(raw) : null;
  } catch {
    return false;
  }
  if (!isHandoffState(state) || !stored || stored.state !== state || typeof stored.at !== 'number') return false;
  const age = now - stored.at;
  return age >= 0 && age < STATE_TTL_MS;
}

/** A hand-over didn't sign in: this address stops sending the browser round, in this tab. */
export function setHandoffFailed(): void {
  try {
    sessionStorage.setItem(FAILED_KEY, '1');
  } catch {
    // ignore
  }
}

/** Signed in or out: the next signed-out page here may go to sign in again (the failed, done and sent marks go). */
export function resetHandoff(): void {
  try {
    sessionStorage.removeItem(FAILED_KEY);
    sessionStorage.removeItem(DONE_KEY);
    sessionStorage.removeItem(SENT_KEY);
  } catch {
    // ignore
  }
}

/** A hand-over just signed in here. */
export function markHandedOver(now = Date.now()): void {
  try {
    sessionStorage.setItem(DONE_KEY, String(now));
  } catch {
    // ignore
  }
}

/**
 * A signed-out page here signs in through the base address: needsHandoff, and
 * no hand-over failed in this tab or signed in only moments ago.
 */
export function shouldHandOff(now = Date.now()): boolean {
  if (!needsHandoff()) return false;
  try {
    if (sessionStorage.getItem(FAILED_KEY) === '1') return false;
    const done = Number(sessionStorage.getItem(DONE_KEY));
    return !(done > 0 && now - done >= 0 && now - done < DONE_GUARD_MS);
  } catch {
    return false; // without storage the way back can't be checked: this address's own sign-in
  }
}

/**
 * A signed-out page on a firm's (or the app's) address may go to the sign-in: it
 * will come back signed in. Not when that can't work in this tab: a hand-over failed here or
 * didn't stick (shouldHandOff), or, with the shared cookie, this tab went there only
 * moments ago and came back still signed out. Going again would be a loop.
 */
export function canGoToSignIn(now = Date.now()): boolean {
  if (needsHandoff()) return shouldHandOff(now);
  try {
    const sent = Number(sessionStorage.getItem(SENT_KEY));
    return !(sent > 0 && now - sent >= 0 && now - sent < SENT_GUARD_MS);
  } catch {
    return true; // nothing to check against: the cookie is shared, so it signs in
  }
}

/**
 * The sign-in page, coming back to `path` on this address afterwards (its full
 * address in `next`). With `state`, the base address then hands the sign-in over
 * here.
 */
export function signInUrlBackTo(path: string, state: string | null = null): string {
  const next = encodeURIComponent(window.location.origin + path);
  return signInUrl(`/login?next=${next}${state ? `&state=${state}` : ''}`);
}

/**
 * Leaves this address (a firm's or the app's) for the sign-in, coming back to
 * `path` signed in: handed over when the cookie isn't shared, straight back when it is. Once this
 * address is confirmed for this page load. Returns a cancel function (for an
 * effect's cleanup).
 */
export function leaveForSignIn(path: string): () => void {
  let live = true;
  hostInfoConfirmed().then(() => {
    if (!live) return;
    // Marked only when this is the move: a page already leaving (signing out, which goes to the
    // sign-in itself) didn't go round, so coming back here soon after must still go to sign in.
    if (!leaveTo(signInUrlBackTo(path, shouldHandOff() ? createHandoffState() : null), { replace: true })) return;
    try {
      sessionStorage.setItem(SENT_KEY, String(Date.now()));
    } catch {
      // ignore
    }
  });
  return () => {
    live = false;
  };
}

/**
 * On the base address once signed in: the hand-over start (a path there) that
 * carries this sign-in to `href`, a firm's, the app's or the admin console's page, when the
 * cookie doesn't reach it and that address sent its `state` along. Else null: the
 * browser just goes to `href` (the shared cookie signs it in there; without a
 * state, that address starts a hand-over of its own).
 */
export function handoffStartPath(href: string, state: string | null): string | null {
  if (!isMultiHost() || hostInfo().sharedSignIn || !isHandoffState(state)) return null;
  const back = handoffReturnUrl(href);
  if (!back || !takesHandoffCode(back)) return null;
  return `/auth/handoff?return=${encodeURIComponent(back.href)}&state=${state}`;
}

/** The page a sign-in page here goes to afterwards (its `next`), as a path on this address; else its start page. */
export function handoffPathFor(next: string | null): string {
  const safe = safeNext(next);
  return (safe && localPath(safe)) ?? '/';
}

/** The start, on the base address, of a hand-over that comes back to `path` on this address. */
export function handoffStartUrl(path: string, state: string): string {
  return signInUrl(`/auth/handoff?return=${encodeURIComponent(window.location.origin + path)}&state=${state}`);
}

/**
 * Leaves for the base address to sign in there, coming back to `path` on this
 * address, once this address is confirmed for this page load. Returns a cancel
 * function (for an effect's cleanup).
 */
export function leaveForHandoff(path: string): () => void {
  return leaveWhenConfirmed(handoffStartUrl(path, createHandoffState()), { replace: true });
}

const bareHostname = (hostname: string) => hostname.toLowerCase().replace(/\.$/, '');

/**
 * The start's `return` address, if a code may go there: another of the app's
 * addresses, over the same http(s) as this page. From an https: page a code
 * never goes to a plain http: address, where anyone on the network could read
 * it (the server ties a code to the host name only, not the scheme).
 */
export function handoffReturnUrl(value: string | null): URL | null {
  if (!value) return null;
  let url: URL;
  try {
    url = new URL(value);
  } catch {
    return null;
  }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') return null;
  if (url.protocol !== window.location.protocol) return null;
  const here = bareHostname(window.location.hostname);
  return isOwnHostname(url.hostname) && bareHostname(url.hostname) !== here ? url : null;
}

/** Labels under the base domain that aren't a firm's, the app's or the admin console's (as the server's FirmHostResolver). */
const NO_CODE_LABELS = ['www', 'api'];

/**
 * Whether `url` signs in with a hand-over code: a firm's, the app's or the admin
 * console's address (lib/hosts.ts HANDOFF_KINDS). The base address (where the
 * sign-in is) and www. never redeem one, and the server issues none for them, so
 * the start sends the browser there without a code.
 */
export function takesHandoffCode(url: URL): boolean {
  const base = hostInfo().baseDomain;
  const name = bareHostname(url.hostname);
  if (!base || !name.endsWith('.' + base)) return false;
  return !NO_CODE_LABELS.includes(name.slice(0, -base.length - 1));
}

/** The way back from the start with a code, to the page `back` asked for (path, query and hash). */
export function handoffFinishUrl(back: URL, state: string, code: string): string {
  const next = back.pathname + back.search + back.hash;
  return `${back.origin}/auth/handoff#code=${encodeURIComponent(code)}&state=${state}&next=${encodeURIComponent(next)}`;
}

/** The way back from the start when no code could be had. */
export function handoffErrorUrl(back: URL, state: string): string {
  return `${back.origin}/auth/handoff#error=1&state=${state}`;
}

/** The code the finish came back with, and the page to go to then. */
export interface HandoffCode {
  code: string;
  next: string | null;
}

/** What a finish's fragment says. */
export function parseHandoffFragment(hash: string): { code: string | null; state: string | null; next: string | null; error: boolean } {
  const params = new URLSearchParams(hash.startsWith('#') ? hash.slice(1) : hash);
  return { code: params.get('code') || null, state: params.get('state'), next: params.get('next'), error: params.has('error') };
}

/**
 * The finish: the code this page was sent back with, if it answers this tab's
 * own hand-over (the state matches, in time), else null. The fragment leaves
 * the address bar at once, and the stored state is used up, either way.
 */
export function takeHandoffCode(now = Date.now()): HandoffCode | null {
  const { pathname, search, hash } = window.location;
  window.history.replaceState(window.history.state, '', pathname + search);
  const answer = parseHandoffFragment(hash);
  const matches = checkHandoffState(answer.state, now);
  return matches && !answer.error && answer.code ? { code: answer.code, next: answer.next } : null;
}
