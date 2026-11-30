/**
 * Which firm this browser tab is working in. Every API request sends it as the
 * `X-Shop-Id` header (services/api.ts), and the server checks it each time, so
 * picking a firm grants nothing by itself.
 *
 * - The selection lives in sessionStorage, so each tab can be on its own firm.
 * - The last firm a person used is kept in localStorage (per person), so a new
 *   tab or a new sign-in starts there.
 * - Both are tied to the person's id: a different sign-in never reuses them.
 *
 * Storage can be unavailable (private mode, blocked site data); everything
 * still works for the life of the page, just without remembering.
 *
 * With a web address per firm (lib/hosts.ts) the page's address decides the
 * firm instead: the selection is pinned, to that firm or to none, and the tab
 * selection and last-used firm above are not read.
 */

const SESSION_KEY = 'munim:firm';
const lastKey = (userId: number) => `munim:last-firm:${userId}`;

interface Selection {
  userId: number;
  shopId: number;
}

function readSession(): Selection | null {
  try {
    const raw = sessionStorage.getItem(SESSION_KEY);
    const parsed = raw ? (JSON.parse(raw) as Partial<Selection>) : null;
    return parsed && typeof parsed.userId === 'number' && typeof parsed.shopId === 'number'
      ? { userId: parsed.userId, shopId: parsed.shopId }
      : null;
  } catch {
    return null;
  }
}

let current: Selection | null = readSession();
/** Multi-host mode: the firm this page's address pins requests to (shopId null = none). Null = not pinned. */
let pinned: { shopId: number | null } | null = null;
/** How many firms the signed-in person has; used to decide when a server mismatch matters. */
let firmCount = 0;

/** The firm requests from this tab are sent for, or null. */
export function selectedShopId(): number | null {
  if (pinned) return pinned.shopId;
  return current?.shopId ?? null;
}

/** This tab's firm, but only if it was chosen by this person. */
export function selectionFor(userId: number): number | null {
  if (pinned) return pinned.shopId;
  return current && current.userId === userId ? current.shopId : null;
}

/** Multi-host mode: requests go for this firm (null = none) whatever the tab selection says. */
export function pinSelection(shopId: number | null) {
  pinned = { shopId };
}

/** Back to the tab selection (one host). */
export function unpin() {
  pinned = null;
}

export function setSelection(userId: number, shopId: number | null) {
  current = shopId == null ? null : { userId, shopId };
  try {
    if (current) {
      sessionStorage.setItem(SESSION_KEY, JSON.stringify(current));
      localStorage.setItem(lastKey(userId), String(shopId));
    } else {
      sessionStorage.removeItem(SESSION_KEY);
    }
  } catch {
    // storage unavailable — the selection still holds for this page
  }
}

/** The firm this person last worked in (any tab), or null. */
export function lastUsedFirm(userId: number): number | null {
  try {
    const v = Number(localStorage.getItem(lastKey(userId)));
    return Number.isInteger(v) && v > 0 ? v : null;
  } catch {
    return null;
  }
}

/** On sign-out or a different sign-in: forget this tab's firm. */
export function clearSelection() {
  current = null;
  try {
    sessionStorage.removeItem(SESSION_KEY);
  } catch {
    // ignore
  }
}

export function setFirmCount(n: number) {
  firmCount = n;
}

export function getFirmCount(): number {
  return firmCount;
}

/** localStorage key for something that belongs to one firm (drafts, retry ids). */
export function firmKey(base: string, shopId: number | null | undefined): string {
  return `${base}:${shopId ?? 'none'}`;
}
