import { isAxiosError } from 'axios';
import api, { forFirm } from '../services/api';
import { firmKey, selectedShopId } from './activeFirm';

/**
 * Imports in the background (31 Oct 2026). The import buttons (Customers, Suppliers, Products,
 * Purchases) and Import Dues' save ask the server to wait IMPORT_WAIT_SECONDS: a file done by then
 * answers as before (201 with what was imported); a bigger one answers 202 with its job, which is
 * followed here (GET /imports/{id}) until it ends, so the page can show how far it has got.
 *
 * An import button's job is kept in localStorage (per firm and list) while it runs, so opening the
 * page again (a refresh) picks it up where it is (`rememberedImport`). Signing out leaves nothing
 * behind that matters: the server shows a job only to whoever started it.
 */

export type ImportKind = 'PRODUCTS' | 'CUSTOMERS' | 'SUPPLIERS' | 'DUES';

export interface ImportJob {
  id: string;
  kind: ImportKind;
  status: 'WAITING' | 'RUNNING' | 'DONE' | 'FAILED';
  /** Records dealt with so far (added, skipped or left out), of `total` (0 while the file is read). */
  done: number;
  total: number;
  /** The import's answer once it's DONE: what its request answers when it's done in time. */
  result?: unknown;
  error?: string | null;
  errorStatus?: number | null;
}

/** Seconds the server waits for an import before answering that it's still going. */
export const IMPORT_WAIT_SECONDS = 2;

/** How often a job is asked how far it's got. */
const POLL_MS = 800;

const KEY = 'munim:import-job';
const keyFor = (shopId: number | null, kind: ImportKind) => firmKey(`${KEY}:${kind}`, shopId);

/** The import of this list still going in the tab's firm when the page was left, if any. */
export function rememberedImport(kind: ImportKind): string | null {
  try {
    return localStorage.getItem(keyFor(selectedShopId(), kind));
  } catch {
    return null;
  }
}

function remember(shopId: number | null, kind: ImportKind, id: string | null) {
  try {
    if (id) localStorage.setItem(keyFor(shopId, kind), id);
    else localStorage.removeItem(keyFor(shopId, kind));
  } catch {
    // storage unavailable: the page can't pick the import up after a refresh
  }
}

const sleep = (ms: number, signal?: AbortSignal) => new Promise<void>((resolve, reject) => {
  const t = window.setTimeout(resolve, ms);
  signal?.addEventListener('abort', () => { window.clearTimeout(t); reject(new DOMException('Aborted', 'AbortError')); }, { once: true });
});

/** An import that can't be followed any more (unknown to the server): nothing to say on a page opened again. */
export class ImportGone extends Error {}

/**
 * Follows job `id` of the tab's firm (`shopId`, as when it started) until it ends: `onProgress`
 * hears each answer; resolves with the import's answer, or rejects with its error in words.
 * A dropped connection is retried a few times. Aborting `signal` stops following (the import goes on,
 * and stays remembered).
 */
export async function followImport(id: string, kind: ImportKind, shopId: number | null,
  onProgress: (job: ImportJob) => void, signal?: AbortSignal): Promise<unknown> {
  let misses = 0;
  for (;;) {
    let job: ImportJob;
    try {
      job = (await api.get<ImportJob>(`/imports/${id}`, { signal, ...(shopId != null ? forFirm(shopId) : {}) })).data;
      misses = 0;
    } catch (e) {
      if (isAxiosError(e) && e.response?.status === 404) {
        remember(shopId, kind, null);
        throw new ImportGone(e.response.data?.error || 'This import can\'t be found any more.');
      }
      if (signal?.aborted || (isAxiosError(e) && e.response) || ++misses > 5) throw e;
      await sleep(POLL_MS * misses, signal);
      continue;
    }
    onProgress(job);
    if (job.status === 'DONE') {
      remember(shopId, kind, null);
      return job.result;
    }
    if (job.status === 'FAILED') {
      remember(shopId, kind, null);
      throw new Error(job.error || 'The import stopped. Import the file again: what\'s already in is skipped.');
    }
    await sleep(POLL_MS, signal);
  }
}

/**
 * The import's answer from its request's reply: the reply itself when the server finished it in
 * time (201), else its job (202), followed to the end. `shopId`: the firm the request was sent for
 * (the tab's, when it was sent). An import button's job is remembered meanwhile (`keep`), so the
 * page picks it up if it's opened again.
 */
export async function importResult(res: { status: number; data: unknown }, kind: ImportKind,
  onProgress: (job: ImportJob) => void,
  { keep = true, signal, shopId = selectedShopId() }: { keep?: boolean; signal?: AbortSignal; shopId?: number | null } = {},
): Promise<unknown> {
  if (res.status !== 202) return res.data;
  const job = res.data as ImportJob;
  if (keep) remember(shopId, kind, job.id);
  onProgress(job);
  return followImport(job.id, kind, shopId, onProgress, signal);
}

/** "Importing 1,200 of 5,000": what a job's progress says, a few words. */
export function importProgressText(job: ImportJob | null, verb = 'Importing'): string {
  if (!job) return `${verb}…`;
  if (job.status === 'WAITING') return 'Waiting for another import…';
  if (job.total <= 0) return 'Reading the file…';
  return `${verb} ${job.done.toLocaleString('en-IN')} of ${job.total.toLocaleString('en-IN')}`;
}
