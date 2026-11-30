import { useEffect, useSyncExternalStore } from 'react';
import { columnsApi, type ColumnDef, type ColumnKind, type ExtraValues, type ListPage } from '../services/columnsApi';
import { selectedShopId } from './activeFirm';

/**
 * The firm's columns on its lists (owner, 16 Nov 2026): built-in columns renamed, hidden or moved, and the
 * firm's own columns. Read once per firm and shared by every list; a save updates every list at once.
 */

export const MAX_OWN_COLUMNS = 10;
export const MAX_COLUMN_NAME = 30;
export const MAX_COLUMN_VALUE = 200;

export const KIND_LABELS: Record<ColumnKind, string> = {
  text: 'Text',
  number: 'Number',
  date: 'Date',
  yesno: 'Yes/No',
  choice: 'Pick list',
};

/** A list's built-in column: its key, its own name, and how a row shows it. */
export interface BuiltInColumn<R> {
  key: string;
  name: string;
  /** Always shown (the record's name). */
  fixed?: boolean;
  cell: (row: R) => React.ReactNode;
  /** The cell's classes (text-center is added). */
  className?: string;
  /** A heading that orders the list when clicked (renamed in the Columns modal only), and what follows its name. */
  onHeadClick?: () => void;
  headTitle?: string;
  headSuffix?: React.ReactNode;
}

/** A column as a list shows it, in order. */
export type ShownColumn<R> =
  | { key: string; name: string; hidden: boolean; mine: false; builtIn: BuiltInColumn<R>; renamed: boolean }
  | { key: string; name: string; hidden: boolean; mine: true; def: ColumnDef };

// ── The shared store ────────────────────────────────────────────────────────

let firm: number | null = null;
let saved: Record<string, ColumnDef[]> | null = null;
let loading: Promise<void> | null = null;
const listeners = new Set<() => void>();
const emit = () => listeners.forEach((l) => l());

function load(): Promise<void> {
  const shopId = selectedShopId();
  if (firm !== shopId) {
    firm = shopId;
    saved = null;
    loading = null;
  }
  if (saved || loading) return loading ?? Promise.resolve();
  loading = columnsApi.getAll()
    .then((res) => {
      if (firm === shopId) {
        saved = res.data ?? {};
        emit();
      }
    })
    .catch(() => {
      // Unread: the lists show their own columns; the next list opened asks again.
      if (firm === shopId) loading = null;
    });
  return loading;
}

function snapshot(): Record<string, ColumnDef[]> | null {
  return firm === selectedShopId() ? saved : null;
}

/** Every list's saved columns (null while they're read). */
export function useSavedColumns(): Record<string, ColumnDef[]> | null {
  const value = useSyncExternalStore(
    (l) => { listeners.add(l); return () => listeners.delete(l); },
    snapshot,
    snapshot,
  );
  useEffect(() => { load(); }, []);
  return value;
}

/** Saves a list's columns and shares the answer with every list. */
const latestSave: Record<string, number> = {};

export async function saveColumns(page: ListPage, columns: ColumnDef[]): Promise<ColumnDef[]> {
  const id = (latestSave[page] = (latestSave[page] ?? 0) + 1);
  const before = saved?.[page];
  // Shown at once; put back if the save fails. An answer to an older save than the newest one isn't
  // shown, so it can't put back a change made since.
  saved = { ...(saved ?? {}), [page]: columns };
  emit();
  try {
    const res = await columnsApi.save(page, columns);
    if (latestSave[page] === id) {
      saved = { ...(saved ?? {}), [page]: res.data };
      emit();
    }
    return res.data;
  } catch (e) {
    if (latestSave[page] === id) {
      const next = { ...(saved ?? {}) };
      if (before) next[page] = before;
      else delete next[page];
      saved = next;
      emit();
    }
    throw e;
  }
}

// ── Arranging a list's columns ──────────────────────────────────────────────

/**
 * A list's columns in order: its saved order, with built-in columns it never saved put back where they
 * belong (after the built-in column before them), and saved built-in keys the website no longer has
 * dropped. `shared` (Inventory) adds the Products' own columns after its own.
 */
export function arrange<R>(builtIns: BuiltInColumn<R>[], savedList: ColumnDef[] | undefined, shared?: ColumnDef[]): ShownColumn<R>[] {
  const byKey = new Map(builtIns.map((b) => [b.key, b]));
  const out: ShownColumn<R>[] = [];
  const placed = new Set<string>();
  for (const c of savedList ?? []) {
    if (!c.key) continue;
    if (c.kind) {
      if (!shared) out.push(own(c));
      continue;
    }
    const b = byKey.get(c.key);
    if (!b || placed.has(b.key)) continue;
    placed.add(b.key);
    const name = c.name?.trim() || b.name;
    out.push({ key: b.key, name, hidden: !b.fixed && !!c.hidden, mine: false, builtIn: b, renamed: name !== b.name });
  }
  builtIns.forEach((b, i) => {
    if (placed.has(b.key)) return;
    const shown: ShownColumn<R> = { key: b.key, name: b.name, hidden: false, mine: false, builtIn: b, renamed: false };
    // After the nearest built-in column before it that is placed; else first.
    let at = 0;
    for (let j = i - 1; j >= 0; j--) {
      const k = out.findIndex((o) => o.key === builtIns[j].key);
      if (k >= 0) { at = k + 1; break; }
    }
    out.splice(at, 0, shown);
    placed.add(b.key);
  });
  if (shared) for (const c of shared) if (c.kind && c.key) out.push(own(c));
  return out;
}

function own<R>(c: ColumnDef): ShownColumn<R> {
  return { key: c.key!, name: c.name ?? '', hidden: !!c.hidden, mine: true, def: c };
}

/** The firm's own columns of a list, in order. */
export function ownColumns(savedList: ColumnDef[] | undefined): ColumnDef[] {
  return (savedList ?? []).filter((c) => c.kind && c.key);
}

/** What a list saves for its columns as shown (`shared` ones left out: they're another list's). */
export function toSaved<R>(cols: ShownColumn<R>[]): ColumnDef[] {
  return cols.map((c) => c.mine
    ? { ...c.def, name: c.name, hidden: c.hidden }
    : {
      key: c.key,
      name: c.renamed ? c.name : null,
      kind: null,
      choices: null,
      hidden: c.hidden,
      builtIn: c.builtIn.name,
    });
}

// ── Values ──────────────────────────────────────────────────────────────────

/** A value as a list shows it ("2 Mar 2027", "Yes", "1,200"). */
export function shownValue(def: ColumnDef, value: string | null | undefined): string {
  const v = value?.trim();
  if (!v) return '';
  switch (def.kind) {
    case 'date': {
      const d = new Date(`${v}T00:00:00`);
      return Number.isNaN(d.getTime()) ? v : d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
    }
    case 'yesno':
      return v === 'yes' ? 'Yes' : v === 'no' ? 'No' : v;
    case 'number': {
      const n = Number(v);
      return Number.isFinite(n) ? n.toLocaleString('en-IN', { maximumFractionDigits: 3 }) : v;
    }
    default:
      return v;
  }
}

/** A record's values as a form keeps them: every own column's, empty when it has none. */
export function formValues(cols: ColumnDef[], extra: ExtraValues | null | undefined): ExtraValues {
  const out: ExtraValues = {};
  for (const c of cols) if (c.key) out[c.key] = extra?.[c.key] ?? '';
  return out;
}

/** True when the form's values differ from the record's (so an edit sends them). */
export function valuesChanged(form: ExtraValues, extra: ExtraValues | null | undefined): boolean {
  return Object.entries(form).some(([k, v]) => (v ?? '').trim() !== (extra?.[k] ?? '').trim());
}

/** The CSV headings and cells of a list's own columns, to add to its Export. */
export function exportColumns(cols: ColumnDef[]): { headers: string[]; cells: (extra: ExtraValues | null | undefined) => string[] } {
  return {
    headers: cols.map((c) => c.name ?? ''),
    cells: (extra) => cols.map((c) => shownValue(c, extra?.[c.key ?? ''])),
  };
}

/** The table's width: the list's own minimum, more when it shows more columns. */
export function tableMinWidth(base: number, baseColumns: number, columns: number): number {
  return Math.max(base, Math.round((base / baseColumns) * columns));
}
