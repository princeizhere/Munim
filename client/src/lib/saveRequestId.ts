/**
 * Ids that make a save safe to retry. The server keeps the id with what it saved,
 * so a second request with the same id (after a timeout, a dropped reply or a
 * page reload) returns the saved record instead of creating another one.
 *
 * The id is tied to the exact request body: retrying the same body reuses it,
 * while any change to the body gets a fresh id. Kept in localStorage so it
 * survives a reload (and in memory when storage is blocked or full, so a retry in
 * this session still has it); clear it once the save succeeds.
 *
 * A dialog (a payment, a load, a return) also clears it each time it opens: an id
 * left from a save whose reply was lost must never swallow a later save that
 * happens to be identical, such as a second payment of the same amount. Its save
 * is that one opening, so it passes `perTab`: the id is kept in sessionStorage (this
 * tab only, still across a reload), and the same dialog open in another tab, saving
 * the same amount at the same time, gets its own id instead of being taken for a retry.
 *
 * Ids are kept per firm: pass the firm the save is for (the page's firm,
 * usePageFirmId), so a save that finishes after a switch clears its own id.
 */
import { SAVE_REQUEST_KEY } from './firmDrafts';

const keyFor = (shopId: number | null, scope: string) => `${SAVE_REQUEST_KEY}:${shopId ?? 'none'}:${scope}`;

function newId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  // randomUUID needs a secure context (https / localhost); fall back for plain-http LAN use.
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

/** Ids whose storage failed (blocked, or full): a retry in this session still finds them. */
const memory = new Map<string, { id: string; sig: string }>();

const storeFor = (perTab: boolean) => (perTab ? sessionStorage : localStorage);

/** Id for saving `body` under `scope` — the same one as last time if the body is unchanged. */
export function saveRequestId(shopId: number | null, scope: string, body: unknown, perTab = false): string {
  const key = keyFor(shopId, scope) + (perTab ? ':tab' : '');
  const sig = JSON.stringify(body);
  // One in memory is newer than storage: it's there because storing it failed.
  let prev: { id?: string; sig?: string } | null | undefined = memory.get(key);
  try {
    prev ??= JSON.parse(storeFor(perTab).getItem(key) ?? 'null');
  } catch { /* unreadable — start fresh */ }
  if (prev?.id && prev.sig === sig) return prev.id;
  const id = newId();
  memory.set(key, { id, sig });
  try {
    storeFor(perTab).setItem(key, JSON.stringify({ id, sig }));
    memory.delete(key);
  } catch { /* storage unavailable — the id in memory still protects retries in this session */ }
  return id;
}

/** Forget the id once its save has succeeded (or the draft is discarded). */
export function clearSaveRequestId(shopId: number | null, scope: string, perTab = false) {
  const key = keyFor(shopId, scope) + (perTab ? ':tab' : '');
  memory.delete(key);
  try {
    storeFor(perTab).removeItem(key);
  } catch { /* ignore */ }
}
