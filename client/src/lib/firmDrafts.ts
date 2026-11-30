import { firmKey } from './activeFirm';

/**
 * Unsaved work belongs to one firm: a bill being made, an order being taken,
 * and the retry ids that stop a re-sent save from creating a second record.
 * Each is stored under its firm's own key, so switching firms never loads one
 * firm's draft into another. Drafts are also the person's own: another sign-in
 * on this browser never sees them, and signing out clears them all (clearDrafts).
 */

/** The bill being made on the Billing page. */
export const ACTIVE_BILL_KEY = 'smartshop:active-bill';
/** The order being taken on the Take Order page. */
export const ORDER_DRAFT_KEY = 'smartshop:order-draft';
/** Retry ids (lib/saveRequestId.ts). */
export const SAVE_REQUEST_KEY = 'smartshop:save-request';

/** localStorage key for the bill being made on the Billing page — one per person and firm. */
export const billDraftKey = (userId: number | null, shopId: number | null) =>
  firmKey(`${ACTIVE_BILL_KEY}:${userId ?? 'none'}`, shopId);

/** localStorage key for the order being taken on the Take Order page — one per person and firm. */
export const orderDraftKey = (userId: number | null, shopId: number | null) =>
  firmKey(`${ORDER_DRAFT_KEY}:${userId ?? 'none'}`, shopId);

/** The localStorage keys that pass `match` (none when storage is unavailable). */
function storedKeys(match: (key: string) => boolean): string[] {
  const keys: string[] = [];
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const key = localStorage.key(i);
      if (key && match(key)) keys.push(key);
    }
  } catch {
    // storage unavailable
  }
  return keys;
}

/** Everyone's Take Order draft for one firm on this browser. */
export const orderDraftKeysOf = (shopId: number | null) => storedKeys((key) => {
  const parts = key.split(':'); // smartshop:order-draft:<userId>:<shopId>
  return key.startsWith(`${ORDER_DRAFT_KEY}:`) && parts.length === 4 && parts[3] === String(shopId ?? 'none');
});

/**
 * On sign-out: every unsaved bill and order on this browser goes, with the retry
 * ids (they hold a copy of what was being saved), so the next person never sees them.
 */
export function clearDrafts() {
  const bases = [ACTIVE_BILL_KEY, ORDER_DRAFT_KEY, SAVE_REQUEST_KEY];
  try {
    for (const key of storedKeys((k) => bases.some((b) => k === b || k.startsWith(`${b}:`)))) localStorage.removeItem(key);
    // A dialog's retry ids are kept for its tab (lib/saveRequestId, perTab).
    for (const key of Object.keys(sessionStorage)) if (key.startsWith(`${SAVE_REQUEST_KEY}:`)) sessionStorage.removeItem(key);
  } catch {
    // storage unavailable — nothing was kept
  }
}

const MIGRATED_KEY = 'munim:drafts-per-firm';
const PER_PERSON_KEY = 'munim:drafts-per-person';

/**
 * One-time upgrades, to the person signing in, of drafts kept by older versions:
 * - the version that had a single firm: its drafts and retry ids (stored without
 *   a firm) move to the firm it was using — the only one there was. A bill draft
 *   and its retry id survive together, so a save retried after the upgrade still
 *   can't create a duplicate bill.
 * - the version with drafts per firm but not per person (until 30 Oct 2026): they
 *   go to the first person signed in after the update, as that version showed them
 *   to whoever signed in; from then on each person's drafts are their own.
 */
export function migrateOldDrafts(userId: number, shopId: number) {
  try {
    const moves: [string, string][] = [];
    if (localStorage.getItem(MIGRATED_KEY) !== '1') {
      moves.push([ACTIVE_BILL_KEY, billDraftKey(userId, shopId)], [ORDER_DRAFT_KEY, orderDraftKey(userId, shopId)]);
      // smartshop:save-request:<scope> → smartshop:save-request:<shopId>:<scope>
      for (const key of storedKeys((k) => k.startsWith(SAVE_REQUEST_KEY + ':') && k.split(':').length === 3)) {
        moves.push([key, `${SAVE_REQUEST_KEY}:${shopId}:${key.split(':')[2]}`]);
      }
    }
    if (localStorage.getItem(PER_PERSON_KEY) !== '1') {
      // smartshop:active-bill:<shopId> → smartshop:active-bill:<userId>:<shopId>, and the same for orders
      for (const base of [ACTIVE_BILL_KEY, ORDER_DRAFT_KEY]) {
        for (const key of storedKeys((k) => k.startsWith(base + ':') && k.split(':').length === 3)) {
          moves.push([key, `${base}:${userId}:${key.split(':')[2]}`]);
        }
      }
    }
    for (const [from, to] of moves) {
      const value = localStorage.getItem(from);
      if (value != null && localStorage.getItem(to) == null) localStorage.setItem(to, value);
      if (value != null) localStorage.removeItem(from);
    }
    localStorage.setItem(MIGRATED_KEY, '1');
    localStorage.setItem(PER_PERSON_KEY, '1');
  } catch {
    // storage unavailable — nothing to move
  }
}
