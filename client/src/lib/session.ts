import type { User } from '../types';
import { authApi } from '../services/authApi';
import { selectedShopId } from './activeFirm';

/**
 * GET /auth/session: what this address is (GET /public/host's answer, for HostGate) and who is
 * signed in (GET /auth/me's answer, for AuthProvider; null when nobody is). One request per page
 * load answers both, where a first visit to an address used to ask one after the other.
 */
export interface SessionAnswer {
  host: unknown;
  me: User | null;
}

interface Pending {
  /** The firm it was asked for (the X-Shop-Id it went with). */
  shopId: number | null;
  answer: Promise<SessionAnswer>;
  /** AuthProvider has used its profile: anything later asks GET /auth/me. */
  profileTaken: boolean;
}

let pending: Pending | null = null;

/** GET /auth/session as index.html asked it, before the app's code arrived (vite.config.ts, openingPageEarly). */
interface EarlySession {
  shopId: number | null;
  answer: Promise<{ data: SessionAnswer; headers: Record<string, string> }>;
}

/**
 * index.html's answer, once, when it was asked for `shopId`: it goes through the same checks as one
 * asked for here (services/api.ts). When it failed, this asks again, as before.
 */
function earlyAnswer(shopId: number | null): Promise<SessionAnswer> | null {
  const page = window as Window & { __munimSession?: EarlySession };
  const early = page.__munimSession;
  delete page.__munimSession;
  if (!early || early.shopId !== shopId) return null;
  return early.answer.then(
    (answered) => authApi.getSession(shopId, answered).then((res) => res.data),
    () => authApi.getSession(shopId).then((res) => res.data),
  );
}

function ask(): Pending {
  const shopId = selectedShopId();
  const answer = earlyAnswer(shopId) ?? authApi.getSession(shopId).then((res) => res.data);
  const entry: Pending = { shopId, answer, profileTaken: false };
  // A failed one is forgotten, so asking again (HostGate's retries) sends a new one.
  entry.answer.catch(() => {
    if (pending === entry) pending = null;
  });
  pending = entry;
  return entry;
}

/** This page load's answer, for HostGate: the one already asked for (by either side), or a new one. */
export function loadSession(): Promise<SessionAnswer> {
  return (pending ?? ask()).answer;
}

/**
 * For AuthProvider's first load: the signed-in person (null = signed out) from this page load's
 * answer (asking for it now if nobody has), when it was asked for the firm this tab asks for now;
 * once only. Null when there's no such answer to use: the caller asks GET /auth/me as before.
 */
export function sessionProfile(): Promise<User | null> | null {
  const entry = pending ?? ask();
  if (entry.profileTaken || entry.shopId !== selectedShopId()) return null;
  entry.profileTaken = true;
  return entry.answer.then((a) => a.me);
}
