import axios, { type AxiosError, type InternalAxiosRequestConfig } from 'axios';
import { API_BASE_URL } from '../lib/apiOrigin';
import { getFirmCount, selectedShopId } from '../lib/activeFirm';
import { adminUrl, forgetHostInfo, hostInfo, hostInfoConfirmed, isFirmHost, isMultiHost, leaveTo } from '../lib/hosts';
import { leaveForSignIn } from '../lib/handoff';
import { APP_UPDATE_CODE } from '../lib/appVersion';

const api = axios.create({
  baseURL: API_BASE_URL,
  headers: {
    'Content-Type': 'application/json',
  },
  withCredentials: true,
});

/** Sign-out is under way (AuthContext): a 401 then is expected and opens nothing. */
let signingOut = false;
export function setSigningOut(on: boolean): void {
  signingOut = on;
}
// Back on a page from the browser's back/forward cache after signing out: 401s act again.
if (typeof window !== 'undefined') {
  window.addEventListener('pageshow', (e) => {
    if (e.persisted) signingOut = false;
  });
}

export const SHOP_HEADER = 'X-Shop-Id';

/**
 * Codes the server sends when the firm a request was made for can't be used. PLAN_EXPIRED:
 * its Demo or paid plan ended while the page was open, so everything in it is blocked until
 * it's renewed (the profile then shows its Renew page).
 */
const FIRM_CODES = new Set(['FIRM_ACCESS', 'NO_OPEN_FIRM', 'FIRM_REQUIRED', 'FIRM_HOST_MISMATCH', 'PLAN_EXPIRED']);

/** Fired when a firm stops being usable; AuthContext recovers (once) for the current firm. */
export const FIRM_ACCESS_LOST = 'munim:firm-access-lost';
/** Fired when the server isn't using the firm this tab sent (an older server build). */
export const SERVER_MISMATCH = 'munim:server-mismatch';
/** Fired when the account was put on hold (a firm Munim paused or removed); AuthContext reloads the profile. */
export const ACCOUNT_ON_HOLD = 'munim:account-on-hold';
/**
 * Fired when Munim's app is past its 7 days on an old version (426, UPDATE_REQUIRED, on any call, sign-in
 * included); the detail is the server's answer. AppUpdate shows the block screen. Never in a browser.
 */
export const APP_UPDATE_REQUIRED = 'munim:app-update-required';

/** Set while this tab has reloaded because its firm address stopped answering; cleared by the next firm answer. */
const HOST_RELOAD_KEY = 'munim:reloaded-for-host';

/**
 * How long a request may go unanswered before it's given up and its page shows the error, so
 * one that never answers can't leave a spinner for ever. Saves get longer: one may wait behind
 * another save of the same products. A call that's slow by nature sets its own `timeout`.
 */
const READ_TIMEOUT_MS = 30_000;
const SAVE_TIMEOUT_MS = 60_000;
/** For uploads read by AI and for file imports: far longer, but still not for ever. */
export const SLOW_CALL_TIMEOUT_MS = 10 * 60_000;

// Every request carries the tab's firm, taken at send time. A request that sets
// the header itself (switching firms) keeps its own.
api.interceptors.request.use((config) => {
  if (!config.timeout) config.timeout = config.method === 'get' ? READ_TIMEOUT_MS : SAVE_TIMEOUT_MS;
  if (!config.headers.has(SHOP_HEADER)) {
    const shopId = selectedShopId();
    if (shopId != null) config.headers.set(SHOP_HEADER, String(shopId));
  }
  return config;
});

/**
 * Request options that send a request for `shopId`, whichever firm this tab is on by the
 * time it goes: the parts of one save stay with the firm it was started in.
 */
export const forFirm = (shopId: number) => ({ headers: { [SHOP_HEADER]: String(shopId) } });

function sentShopId(config: { headers?: { get?: (name: string) => unknown } } | undefined): number | null {
  const v = Number(config?.headers?.get?.(SHOP_HEADER));
  return Number.isInteger(v) && v > 0 ? v : null;
}

/**
 * This firm address no longer has a firm (the firm was removed, or given another
 * name before it started). Forget what this address was and reload once, so
 * HostGate asks the server again and shows "No firm at this address".
 * Only once per tab, so a server that keeps answering this can't cause a loop.
 */
function reloadForHost() {
  forgetHostInfo();
  let reloaded = true;
  try {
    reloaded = sessionStorage.getItem(HOST_RELOAD_KEY) === '1';
    if (!reloaded) sessionStorage.setItem(HOST_RELOAD_KEY, '1');
  } catch {
    // storage unavailable — never reload, so it can't loop
  }
  if (!reloaded) window.location.reload();
}

/**
 * A read tried once more, a second later, when the network dropped it or a gateway on the way
 * had a blip (502-504 not from the server itself): a phone's connection often comes back by
 * then. Never a save, never a cancelled or timed-out request, never twice. Null when it isn't.
 */
function retryRead(error: AxiosError): Promise<unknown> | null {
  const config = error.config as (InternalAxiosRequestConfig & { retried?: boolean }) | undefined;
  if (!config || config.method !== 'get' || config.retried || config.signal?.aborted) return null;
  const status = error.response?.status;
  const blip = error.code === 'ERR_NETWORK'
    || ((status === 502 || status === 503 || status === 504) && typeof error.response?.data !== 'object');
  if (!blip) return null;
  config.retried = true;
  return new Promise((resolve) => setTimeout(resolve, 1000)).then(() => api(config));
}

api.interceptors.response.use(
  (response) => {
    const used = response.headers?.['x-shop-id-used'] as string | undefined;
    // A firm answered, so this address works again.
    if (used && used !== 'none') {
      try { sessionStorage.removeItem(HOST_RELOAD_KEY); } catch { /* ignore */ }
    }
    // The server says which firm it used. If it isn't the one this tab sent, the
    // server is older than the app; only matters for people with several firms.
    const sent = sentShopId(response.config);
    if (sent != null && getFirmCount() > 1) {
      if (used === undefined || (used !== 'none' && used !== String(sent))) {
        window.dispatchEvent(new CustomEvent(SERVER_MISMATCH));
      } else if (used === String(sent)) {
        try { sessionStorage.removeItem('munim:reloaded-for-mismatch'); } catch { /* ignore */ }
      }
    }
    return response;
  },
  (error) => {
    const retried = retryRead(error);
    if (retried) return retried;
    const status = error.response?.status;
    // Signing out: a request still on its way comes back 401 and must not open the sign-in page
    // (the landing page is where sign-out goes, owner 15 Nov 2026).
    if (status === 401 && !signingOut && !error.config?.url?.includes('/auth/me') && window.location.pathname !== '/login') {
      // With an address per firm, sign-in brings the person back to this page. A firm's
      // address and the app's have no sign-in of their own: the base address's, straight away.
      const { pathname, search, hash } = window.location;
      if (isFirmHost() || (isMultiHost() && hostInfo().kind === 'APP')) leaveForSignIn(pathname + search + hash);
      else window.location.href = isMultiHost() ? `/login?next=${encodeURIComponent(pathname + search + hash)}` : '/login';
    }
    const code = error.response?.data?.code as string | undefined;
    if (status === 426 && code === APP_UPDATE_CODE) {
      window.dispatchEvent(new CustomEvent(APP_UPDATE_REQUIRED, { detail: error.response.data }));
    } else if (status === 404 && code === 'FIRM_NOT_FOUND' && isMultiHost()) {
      reloadForHost();
    } else if ((status === 403 || status === 409) && code && FIRM_CODES.has(code)) {
      window.dispatchEvent(new CustomEvent(FIRM_ACCESS_LOST, { detail: { shopId: sentShopId(error.config), code } }));
    } else if (status === 403 && code === 'ACCOUNT_ON_HOLD') {
      window.dispatchEvent(new CustomEvent(ACCOUNT_ON_HOLD));
    } else if (status === 403 && code === 'ADMIN_HOST_ONLY' && isMultiHost() && hostInfo().kind !== 'ADMIN') {
      // The admin console answers only on its own address. Decided again once this
      // address is confirmed for this page load: a cached answer may be out of date.
      const { pathname, search } = window.location;
      hostInfoConfirmed().then(() => {
        if (isMultiHost() && hostInfo().kind !== 'ADMIN') leaveTo(adminUrl(pathname + search));
      });
    }
    return Promise.reject(error);
  }
);

export default api;
