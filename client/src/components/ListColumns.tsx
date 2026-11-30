import { useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { Columns3, Eye, EyeOff, Menu, Pencil, Plus, Trash2, X } from 'lucide-react';
import ConfirmDialog from './ConfirmDialog';
import { useToast } from '../context/ToastContext';
import { useAuth } from '../context/AuthContext';
import { shownError } from './OrderShared';
import type { ColumnDef, ColumnKind, ExtraValues, ListPage } from '../services/columnsApi';
import {
  arrange, KIND_LABELS, MAX_COLUMN_NAME, MAX_COLUMN_VALUE, MAX_OWN_COLUMNS, ownColumns, saveColumns, shownValue,
  toSaved, useSavedColumns, type BuiltInColumn, type ShownColumn,
} from '../lib/columns';

/**
 * A list's columns (owner, 16 Nov 2026): the Columns button and its modal, the table's headings and the
 * cells and form fields of the firm's own columns. Each list keeps its own table; it draws its headings
 * and cells from {@link usePageColumns}' `visible`, in order.
 */

/** Who changes a list's columns: the Owner and Managers (owner, 16 Nov 2026), with that list's edit permission. */
const EDIT: Record<ListPage, string> = {
  products: 'PRODUCTS_MANAGE',
  inventory: 'INVENTORY_MANAGE',
  customers: 'CUSTOMERS_MANAGE',
  suppliers: 'SUPPLIERS_MANAGE',
  bills: 'BILLS_MANAGE',
};

const TITLES: Record<ListPage, string> = {
  products: 'Products',
  inventory: 'Inventory',
  customers: 'Customers',
  suppliers: 'Suppliers',
  bills: 'Bills',
};

const ONE: Record<ListPage, string> = {
  products: 'product',
  inventory: 'product',
  customers: 'customer',
  suppliers: 'supplier',
  bills: 'bill',
};

export interface PageColumns<R> {
  /** Every column, in order, hidden ones too. */
  all: ShownColumn<R>[];
  /** The columns the table shows, in order. */
  visible: ShownColumn<R>[];
  /** The firm's own columns of this list (for Inventory: the Products' ones), for forms and Export. */
  own: ColumnDef[];
  /** Can change the built-in columns / the own columns. */
  canEdit: boolean;
  canEditOwn: boolean;
  commit: (next: ShownColumn<R>[]) => Promise<void>;
  page: ListPage;
}

/** A list's columns as the firm set them. Inventory shows the Products' own columns after its own. */
// eslint-disable-next-line react-refresh/only-export-components
export function usePageColumns<R>(page: ListPage, builtIns: BuiltInColumn<R>[]): PageColumns<R> {
  const saved = useSavedColumns();
  const { hasPermission, user } = useAuth();
  const { showToast } = useToast();
  const shared = page === 'inventory';
  const role = user?.selectedFirm?.role;
  const leads = role === 'OWNER' || role === 'MANAGER';
  const all = useMemo(
    () => arrange(builtIns, saved?.[page], shared ? ownColumns(saved?.products) : undefined),
    [saved, page, builtIns, shared],
  );
  const canEdit = leads && hasPermission(EDIT[page]);
  const canEditOwn = leads && hasPermission(shared ? EDIT.products : EDIT[page]);

  const commit = async (next: ShownColumn<R>[]) => {
    try {
      if (!shared) {
        await saveColumns(page, toSaved(next));
        return;
      }
      const builtInPart = next.filter((c) => !c.mine);
      const ownPart = toSaved(next.filter((c) => c.mine));
      const was = all.filter((c) => c.mine).map((c) => JSON.stringify(c.mine ? c.def : null)).join('|');
      const now = ownPart.map((c) => JSON.stringify(c)).join('|');
      await saveColumns('inventory', toSaved(builtInPart));
      if (was !== now) await saveColumns('products', withOwn(saved?.products ?? [], ownPart));
    } catch (e) {
      showToast(shownError(e, "Couldn't change the columns"), 'error');
      throw e;
    }
  };

  return {
    all,
    visible: all.filter((c) => !c.hidden),
    own: shared ? ownColumns(saved?.products) : ownColumns(saved?.[page]),
    canEdit,
    canEditOwn,
    commit,
    page,
  };
}

/** A list's saved columns with its own ones replaced by `own`, in their places (new ones at the end). */
function withOwn(list: ColumnDef[], own: ColumnDef[]): ColumnDef[] {
  const out: ColumnDef[] = [];
  let i = 0;
  for (const c of list) {
    if (!c.kind) out.push(c);
    else if (i < own.length) out.push(own[i++]);
  }
  while (i < own.length) out.push(own[i++]);
  return out;
}

// ── The Columns button ─────────────────────────────────────────────────────

export function ColumnsButton<R>({ cols, style, className }: { cols: PageColumns<R>; style?: React.CSSProperties; className?: string }) {
  const [open, setOpen] = useState(false);
  if (!cols.canEdit && !cols.canEditOwn) return null;
  return (
    <>
      <button type="button" onClick={() => setOpen(true)} style={style} className={className} title="Rename, hide, move or add columns">
        <Columns3 size={14} />
        Columns
      </button>
      {open && <ColumnsModal cols={cols} onClose={() => setOpen(false)} />}
    </>
  );
}

// ── The Columns modal ──────────────────────────────────────────────────────

const iconBtn = 'w-8 h-8 shrink-0 rounded-lg flex items-center justify-center text-outline hover:bg-surface-container-high hover:text-on-surface transition-colors disabled:opacity-30 disabled:cursor-not-allowed disabled:hover:bg-transparent';

interface DragState {
  key: string;
  from: number;
  to: number;
  min: number;
  max: number;
  pid: number;
  startY: number;
  y: number;
  startScroll: number;
  tops: number[];
  hs: number[];
  h: number;
  raf: number;
}

function ColumnsModal<R>({ cols, onClose }: { cols: PageColumns<R>; onClose: () => void }) {
  const { showToast } = useToast();
  const { all, page } = cols;
  const shared = page === 'inventory';
  const [renaming, setRenaming] = useState<string | null>(null);
  const [renameText, setRenameText] = useState('');
  const [adding, setAdding] = useState(false);
  const [deleting, setDeleting] = useState<ShownColumn<R> | null>(null);
  const [landed, setLanded] = useState<string | null>(null);
  // A change is saving: the next waits for it, so two saves never cross (a new column gets its key first).
  const [busy, setBusy] = useState(false);
  const listRef = useRef<HTMLDivElement>(null);
  const drag = useRef<DragState | null>(null);
  const lastDragEnd = useRef(0);

  const ownCount = all.filter((c) => c.mine).length;
  const editable = (c: ShownColumn<R>) => (c.mine ? cols.canEditOwn : cols.canEdit);

  useEffect(() => {
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape' || deleting) return;
      if (renaming) { setRenaming(null); return; }
      if (adding) { setAdding(false); return; }
      onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => { document.body.style.overflow = prev; window.removeEventListener('keydown', onKey); };
  }, [onClose, renaming, adding, deleting]);

  useEffect(() => {
    if (!landed) return;
    const t = setTimeout(() => setLanded(null), 1000);
    return () => clearTimeout(t);
  }, [landed]);

  const run = async (next: ShownColumn<R>[], done?: string) => {
    setBusy(true);
    try {
      await cols.commit(next);
      if (done) showToast(done, 'success');
    } catch {
      // commit showed why
    } finally {
      setBusy(false);
    }
  };

  const nameTaken = (name: string, except?: string) =>
    all.some((c) => c.key !== except && c.name.trim().toLowerCase() === name.trim().toLowerCase());

  const startRename = (c: ShownColumn<R>) => { if (busy) return; setRenaming(c.key); setRenameText(c.name); };
  const finishRename = (c: ShownColumn<R>) => {
    const name = renameText.trim().replace(/\s+/g, ' ');
    setRenaming(null);
    if (!name || name === c.name) return;
    if (name.length > MAX_COLUMN_NAME) { showToast(`A column name can be at most ${MAX_COLUMN_NAME} letters`, 'error'); return; }
    if (nameTaken(name, c.key)) { showToast(`There's already a column called "${name}"`, 'error'); return; }
    run(all.map((x) => x.key !== c.key ? x : rename(x, name)), `Renamed to "${name}"`);
  };
  const toggleHidden = (c: ShownColumn<R>) => !busy && run(all.map((x) => x.key !== c.key ? x : { ...x, hidden: !x.hidden }));
  const remove = (c: ShownColumn<R>) => {
    const row = listRef.current?.querySelector<HTMLElement>(`[data-col="${CSS.escape(c.key)}"]`);
    if (row) { row.style.opacity = '0'; row.style.transform = 'translateX(24px)'; }
    setTimeout(() => run(all.filter((x) => x.key !== c.key), `${c.name} deleted`), 180);
  };
  const add = (def: ColumnDef) => run([...all, { key: `new-${Date.now()}`, name: def.name ?? '', hidden: false, mine: true, def }], `${def.name} added`);

  // ── Drag to move: hold ☰. The row lifts and follows the pointer, the others slide out of the way, and
  // on letting go it settles into its place. Pointer events, so a mouse and a finger both work.
  const rowsEls = () => Array.from(listRef.current?.querySelectorAll<HTMLElement>('[data-col]') ?? []);
  const groupOf = (c: ShownColumn<R>) => (shared ? (c.mine ? 'own' : 'list') : 'all');
  const range = (i: number): [number, number] => {
    const g = groupOf(all[i]);
    const idx = all.map((c, k) => (groupOf(c) === g ? k : -1)).filter((k) => k >= 0);
    return [idx[0], idx[idx.length - 1]];
  };

  const layout = () => {
    const d = drag.current;
    const list = listRef.current;
    if (!d || !list) return;
    const els = rowsEls();
    const dy = d.y - d.startY + (list.scrollTop - d.startScroll);
    els[d.from].style.transform = `translateY(${dy}px) scale(1.02)`;
    const mid = d.tops[d.from] + d.h / 2 + dy;
    let to = d.from;
    for (let k = d.min; k <= d.max; k++) {
      const m = d.tops[k] + d.hs[k] / 2;
      if (k > d.from && mid > m) to = k;
      if (k < d.from && mid < m && to === d.from) to = k;
    }
    d.to = to;
    els.forEach((el, k) => {
      if (k === d.from) return;
      const shift = d.from < k && k <= to ? -d.h : to <= k && k < d.from ? d.h : 0;
      el.style.transform = shift ? `translateY(${shift}px)` : '';
    });
  };

  const tick = () => {
    const d = drag.current;
    const list = listRef.current;
    if (!d || !list) return;
    // Near the top or bottom of the list, it scrolls by itself.
    const r = list.getBoundingClientRect();
    const edge = 44;
    const v = d.y < r.top + edge ? -Math.ceil((r.top + edge - d.y) / 5) : d.y > r.bottom - edge ? Math.ceil((d.y - r.bottom + edge) / 5) : 0;
    if (v) { list.scrollTop += v; layout(); }
    d.raf = requestAnimationFrame(tick);
  };

  const onGripDown = (e: React.PointerEvent<HTMLButtonElement>, i: number) => {
    if (e.button !== 0 || drag.current || busy || !editable(all[i])) return;
    e.preventDefault();
    const list = listRef.current;
    if (!list) return;
    const els = rowsEls();
    const [min, max] = range(i);
    drag.current = {
      key: all[i].key, from: i, to: i, min, max, pid: e.pointerId, startY: e.clientY, y: e.clientY,
      startScroll: list.scrollTop, tops: els.map((el) => el.offsetTop), hs: els.map((el) => el.offsetHeight),
      h: els[i].offsetHeight, raf: 0,
    };
    e.currentTarget.setPointerCapture(e.pointerId);
    els[i].classList.add('col-dragging');
    els[i].style.transform = 'scale(1.02)';
    document.body.classList.add('col-is-dragging');
    drag.current.raf = requestAnimationFrame(tick);
  };

  const onGripMove = (e: React.PointerEvent) => {
    const d = drag.current;
    if (!d || e.pointerId !== d.pid) return;
    d.y = e.clientY;
    layout();
  };

  const onGripUp = (e: React.PointerEvent) => {
    const d = drag.current;
    if (!d || e.pointerId !== d.pid) return;
    drag.current = null;
    cancelAnimationFrame(d.raf);
    lastDragEnd.current = performance.now();
    document.body.classList.remove('col-is-dragging');
    const to = e.type === 'pointercancel' ? d.from : d.to;
    const els = rowsEls();
    const final = to > d.from ? d.tops[to] + d.hs[to] - d.h - d.tops[d.from] : d.tops[to] - d.tops[d.from];
    els[d.from].classList.remove('col-dragging');
    els[d.from].style.transform = `translateY(${final}px)`;
    setTimeout(() => {
      // The new order is drawn by React: the slide is cleared first, with no animation.
      for (const el of rowsEls()) { el.style.transition = 'none'; el.style.transform = ''; }
      requestAnimationFrame(() => { for (const el of rowsEls()) el.style.transition = ''; });
      if (to !== d.from) {
        const next = [...all];
        const [moved] = next.splice(d.from, 1);
        next.splice(to, 0, moved);
        setLanded(moved.key);
        run(next);
      }
    }, 230);
  };

  const onGripKey = (e: React.KeyboardEvent, i: number) => {
    if (e.key !== 'ArrowUp' && e.key !== 'ArrowDown') return;
    e.preventDefault();
    if (busy) return;
    const [min, max] = range(i);
    const to = i + (e.key === 'ArrowUp' ? -1 : 1);
    if (to < min || to > max || !editable(all[i])) return;
    const next = [...all];
    const [moved] = next.splice(i, 1);
    next.splice(to, 0, moved);
    setLanded(moved.key);
    run(next).then(() => {
      requestAnimationFrame(() => listRef.current?.querySelector<HTMLElement>(`[data-grip="${CSS.escape(moved.key)}"]`)?.focus());
    });
  };

  const note = (c: ShownColumn<R>) => {
    if (c.mine) {
      const d = c.def;
      return `Your column · ${KIND_LABELS[d.kind as ColumnKind] ?? ''}${d.choices?.length ? `: ${d.choices.join(', ')}` : ''}`;
    }
    // A renamed one too: its old name isn't shown (owner, 16 Nov 2026).
    return 'Built in';
  };

  return createPortal(
    <div
      role="dialog"
      aria-modal="true"
      aria-label="Columns"
      onMouseDown={(e) => { if (e.target === e.currentTarget && performance.now() - lastDragEnd.current > 300) onClose(); }}
      className="list-columns fixed inset-0 z-[60] flex items-center justify-center p-4"
      style={{ background: 'rgba(41, 38, 27, 0.35)', backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)', animation: 'fadeIn 0.18s ease-out' }}
    >
      <div
        className="list-columns-card bg-white w-full sm:max-w-lg flex flex-col max-h-[calc(100dvh-2rem)] sm:max-h-[88vh] rounded-[22px]"
        style={{ boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)' }}
      >
        <div className="flex items-start justify-between gap-3 px-6 pt-6 pb-3">
          <div className="min-w-0">
            <h3 className="text-lg font-bold text-on-surface m-0">Columns · {TITLES[page]}</h3>
            <p className="text-xs text-outline mt-0.5">
              Rename, hide, add your own, or hold <Menu size={12} className="inline -mt-0.5" /> and drag to move.
              {shared && ' Your own columns here are the Products ones: changing them changes Products too.'}
            </p>
          </div>
          <button type="button" onClick={onClose} className={iconBtn} aria-label="Close"><X size={18} /></button>
        </div>

        <div ref={listRef} className="px-4 flex-1 min-h-0 overflow-y-auto relative">
          {all.map((c, i) => {
            const canChange = editable(c);
            const fixed = !c.mine && !!c.builtIn.fixed;
            const sub = note(c);
            return (
              <div
                key={c.key}
                data-col={c.key}
                className={`list-col-row flex items-center gap-1.5 pl-1 pr-2 py-2 rounded-xl ${c.hidden ? 'opacity-60' : ''} ${landed === c.key ? 'col-landed' : ''}`}
              >
                <button
                  type="button"
                  data-grip={c.key}
                  className="col-grip"
                  disabled={!canChange}
                  title="Hold and drag to move"
                  aria-label={`Move ${c.name}: hold and drag, or use the arrow keys`}
                  onPointerDown={(e) => onGripDown(e, i)}
                  onPointerMove={onGripMove}
                  onPointerUp={onGripUp}
                  onPointerCancel={onGripUp}
                  onKeyDown={(e) => onGripKey(e, i)}
                >
                  <Menu size={18} />
                </button>
                <div className="flex-1 min-w-0">
                  {renaming === c.key ? (
                    <input
                      autoFocus
                      value={renameText}
                      maxLength={MAX_COLUMN_NAME}
                      onChange={(e) => setRenameText(e.target.value)}
                      onFocus={(e) => e.target.select()}
                      onBlur={() => finishRename(c)}
                      onKeyDown={(e) => { if (e.key === 'Enter') (e.target as HTMLInputElement).blur(); }}
                      className="w-full text-sm font-semibold text-on-surface bg-white rounded-lg px-2 py-1 outline-none ring-2 ring-primary/30"
                    />
                  ) : (
                    <div className="text-sm font-semibold text-on-surface truncate">{c.name}</div>
                  )}
                  <div className="text-[11px] text-outline truncate">{sub}</div>
                </div>
                <button type="button" className={iconBtn} disabled={!canChange} onClick={() => startRename(c)} aria-label={`Rename ${c.name}`} data-tooltip="Rename">
                  <Pencil size={15} />
                </button>
                <button
                  type="button"
                  className={iconBtn}
                  disabled={!canChange || fixed}
                  onClick={() => toggleHidden(c)}
                  aria-label={c.hidden ? `Show ${c.name}` : `Hide ${c.name}`}
                  data-tooltip={fixed ? 'Always shown' : c.hidden ? 'Show' : 'Hide'}
                >
                  {c.hidden ? <EyeOff size={15} /> : <Eye size={15} />}
                </button>
                {c.mine ? (
                  <button
                    type="button"
                    className={`${iconBtn} hover:!bg-red-50 hover:!text-red-600`}
                    disabled={!canChange}
                    onClick={() => { if (!busy) setDeleting(c); }}
                    aria-label={`Delete ${c.name}`}
                    data-tooltip="Delete"
                  >
                    <Trash2 size={15} />
                  </button>
                ) : <span className="w-8 shrink-0" />}
              </div>
            );
          })}
        </div>

        <div className="border-t border-outline-variant/30 px-6 py-5">
          {adding ? (
            <AddColumnForm
              nameTaken={(n) => nameTaken(n)}
              onCancel={() => setAdding(false)}
              onAdd={(def) => { setAdding(false); add(def); }}
            />
          ) : cols.canEditOwn ? (
            <button
              type="button"
              onClick={() => { if (!busy) setAdding(true); }}
              disabled={ownCount >= MAX_OWN_COLUMNS}
              className="w-full h-11 rounded-xl border-2 border-dashed border-primary/40 text-primary text-sm font-semibold flex items-center justify-center gap-1.5 hover:bg-primary-container/30 disabled:opacity-50 disabled:cursor-not-allowed transition-colors"
            >
              <Plus size={15} /> Add column <span className="text-[11px] font-medium text-outline">({ownCount}/{MAX_OWN_COLUMNS})</span>
            </button>
          ) : (
            <p className="text-xs text-outline text-center">Only the Owner or a Manager who can edit Products adds columns here.</p>
          )}
        </div>
      </div>

      <ConfirmDialog
        open={deleting != null}
        title={`Delete "${deleting?.name ?? ''}"?`}
        message={`What's filled in it on every ${ONE[page]} goes too, and this can't be undone.`}
        confirmLabel="Delete column"
        onCancel={() => setDeleting(null)}
        onConfirm={() => { const c = deleting; setDeleting(null); if (c) remove(c); }}
      />
    </div>,
    document.body,
  );
}

function rename<R>(c: ShownColumn<R>, name: string): ShownColumn<R> {
  if (c.mine) return { ...c, name, def: { ...c.def, name } };
  return { ...c, name, renamed: name !== c.builtIn.name };
}

const KINDS: ColumnKind[] = ['text', 'number', 'date', 'yesno', 'choice'];

function AddColumnForm({ nameTaken, onCancel, onAdd }: {
  nameTaken: (name: string) => boolean;
  onCancel: () => void;
  onAdd: (def: ColumnDef) => void;
}) {
  const [name, setName] = useState('');
  const [kind, setKind] = useState<ColumnKind>('text');
  const [choices, setChoices] = useState('');
  const [error, setError] = useState<string | null>(null);

  const submit = () => {
    const n = name.trim().replace(/\s+/g, ' ');
    const list = [...new Set(choices.split(',').map((s) => s.trim()).filter(Boolean))];
    const problem = !n ? 'Type a name.'
      : nameTaken(n) ? `There's already a column called "${n}".`
        : kind === 'choice' && list.length < 2 ? 'Type at least 2 choices, with commas between them.'
          : null;
    if (problem) { setError(problem); return; }
    onAdd({ key: null, name: n, kind, choices: kind === 'choice' ? list : null, hidden: false });
  };

  return (
    <div className="space-y-3">
      <div>
        <label className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Column name</label>
        <input
          autoFocus
          value={name}
          maxLength={MAX_COLUMN_NAME}
          onChange={(e) => { setName(e.target.value); setError(null); }}
          onKeyDown={(e) => { if (e.key === 'Enter') submit(); }}
          placeholder="Rack no., Expiry, Route…"
          className="w-full mt-1 px-3.5 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20"
        />
      </div>
      <div>
        <label className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Kind</label>
        <div className="flex flex-wrap gap-1.5 mt-1">
          {KINDS.map((k) => (
            <button
              key={k}
              type="button"
              onClick={() => { setKind(k); setError(null); }}
              className={`h-8 px-3 rounded-lg text-xs font-semibold border transition-colors ${kind === k ? 'border-primary bg-primary-container text-primary' : 'border-outline-variant/60 text-on-surface-variant hover:bg-surface-container-low'}`}
            >
              {KIND_LABELS[k]}
            </button>
          ))}
        </div>
      </div>
      {kind === 'choice' && (
        <div>
          <label className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Choices</label>
          <input
            value={choices}
            onChange={(e) => { setChoices(e.target.value); setError(null); }}
            placeholder="North, South, Market"
            className="w-full mt-1 px-3.5 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20"
          />
        </div>
      )}
      {error && <p className="text-xs text-red-600">{error}</p>}
      <div className="flex justify-end gap-2">
        <button type="button" onClick={onCancel} className="h-9 px-4 rounded-xl border-[1.5px] border-outline-variant text-on-surface-variant text-[13px] font-semibold hover:bg-surface-container-low">Cancel</button>
        <button type="button" onClick={submit} className="h-9 px-4 rounded-xl bg-primary text-white text-[13px] font-semibold hover:opacity-90">Add column</button>
      </div>
    </div>
  );
}

// ── Table headings and cells ───────────────────────────────────────────────

/** A table heading. Double-click renames it, for whoever can change the list's columns. */
export function ColumnHeading<R>({ col, cols, className }: { col: ShownColumn<R>; cols: PageColumns<R>; className?: string }) {
  const [editing, setEditing] = useState(false);
  const [text, setText] = useState(col.name);
  const { showToast } = useToast();
  const can = col.mine ? cols.canEditOwn : cols.canEdit;
  const base = className ?? 'text-[11px] font-semibold text-outline uppercase tracking-[0.05em] text-center';
  if (editing) {
    const finish = () => {
      setEditing(false);
      const name = text.trim().replace(/\s+/g, ' ');
      if (!name || name === col.name) return;
      if (cols.all.some((c) => c.key !== col.key && c.name.trim().toLowerCase() === name.toLowerCase())) {
        showToast(`There's already a column called "${name}"`, 'error');
        return;
      }
      cols.commit(cols.all.map((c) => (c.key === col.key ? rename(c, name) : c))).catch(() => {});
    };
    return (
      <input
        autoFocus
        value={text}
        maxLength={MAX_COLUMN_NAME}
        onChange={(e) => setText(e.target.value)}
        onFocus={(e) => e.target.select()}
        onBlur={finish}
        onKeyDown={(e) => {
          if (e.key === 'Enter') (e.target as HTMLInputElement).blur();
          if (e.key === 'Escape') { setText(col.name); setEditing(false); }
        }}
        className="w-full min-w-0 text-center text-sm font-semibold text-on-surface bg-surface-container-low rounded-lg px-2 py-1 outline-none ring-2 ring-primary/30"
      />
    );
  }
  if (!col.mine && col.builtIn.onHeadClick) {
    return (
      <button type="button" onClick={col.builtIn.onHeadClick} title={col.builtIn.headTitle} className={`${base} hover:text-on-surface`}>
        {col.name}{col.builtIn.headSuffix}
      </button>
    );
  }
  return (
    <span
      className={`${base} truncate ${can ? 'cursor-text' : ''}`}
      title={can ? `${col.name} · double-click to rename` : col.name}
      onDoubleClick={can ? () => { setText(col.name); setEditing(true); } : undefined}
    >
      {col.name}
    </span>
  );
}

/** A table cell: a built-in column's own cell, or the firm's own column's value. */
export function ColumnCell<R>({ col, row, extra, className }: {
  col: ShownColumn<R>;
  row: R;
  extra: ExtraValues | null | undefined;
  className?: string;
}) {
  if (!col.mine) {
    return <div className={`text-center min-w-0 ${col.builtIn.className ?? 'text-sm text-on-surface'}`}>{col.builtIn.cell(row)}</div>;
  }
  const v = shownValue(col.def, extra?.[col.key]);
  if (col.def.kind === 'yesno' && v) {
    return (
      <div className="text-center">
        <span className={`inline-flex px-2 py-0.5 rounded-full text-[11px] font-semibold ${v === 'Yes' ? 'bg-green-100 text-green-700' : 'bg-surface-container-high text-on-surface-variant'}`}>{v}</span>
      </div>
    );
  }
  return (
    <div className={`text-center text-sm text-on-surface truncate min-w-0 ${className ?? ''}`} title={v || undefined}>
      {v || <span className="text-outline">—</span>}
    </div>
  );
}

// ── Form fields ────────────────────────────────────────────────────────────

/**
 * The firm's own columns in a record's Add/Edit form, below its usual fields and looking like them
 * (owner, 16 Nov 2026: no "Your columns" heading or line). Two a row on wider screens; an odd last one
 * takes the whole row, so the form stays even.
 */
export function OwnColumnFields({ cols, values, onChange, labelClassName, inputClassName }: {
  cols: ColumnDef[];
  values: ExtraValues;
  onChange: (next: ExtraValues) => void;
  labelClassName?: string;
  inputClassName?: string;
}) {
  if (cols.length === 0) return null;
  const label = labelClassName ?? 'block text-xs font-semibold text-on-surface-variant mb-1.5';
  const input = inputClassName ?? 'w-full px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20';
  const set = (key: string, v: string) => onChange({ ...values, [key]: v });
  return (
      <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
        {cols.map((c, i) => {
          const key = c.key ?? '';
          const v = values[key] ?? '';
          const cell = cols.length % 2 === 1 && i === cols.length - 1 ? 'sm:col-span-2 min-w-0' : 'min-w-0';
          if (c.kind === 'yesno') {
            return (
              <div key={key} className={cell}>
                <span className={label}>{c.name}</span>
                <div className="flex gap-2">
                  {(['yes', 'no'] as const).map((o) => (
                    <button
                      key={o}
                      type="button"
                      onClick={() => set(key, v === o ? '' : o)}
                      className={`flex-1 h-10 px-4 rounded-xl text-sm font-semibold border transition-colors ${v === o ? 'border-primary bg-primary-container text-primary' : 'border-outline-variant/60 text-on-surface-variant hover:bg-surface-container-low'}`}
                    >
                      {o === 'yes' ? 'Yes' : 'No'}
                    </button>
                  ))}
                </div>
              </div>
            );
          }
          if (c.kind === 'choice') {
            return (
              <div key={key} className={cell}>
                <label className={label}>{c.name}</label>
                <select value={v} onChange={(e) => set(key, e.target.value)} className={input}>
                  <option value="">—</option>
                  {(c.choices ?? []).map((o) => <option key={o} value={o}>{o}</option>)}
                </select>
              </div>
            );
          }
          return (
            <div key={key} className={cell}>
              <label className={label}>{c.name}</label>
              <input
                type={c.kind === 'date' ? 'date' : 'text'}
                inputMode={c.kind === 'number' ? 'decimal' : undefined}
                value={v}
                maxLength={MAX_COLUMN_VALUE}
                onChange={(e) => set(key, e.target.value)}
                className={input}
              />
            </div>
          );
        })}
      </div>
  );
}

/**
 * One own column's value in a review table's cell, by its kind (owner, 22 Nov 2026): a date picker, a
 * Yes/No choice, its pick list's choices, a number box, or text. Empty = none.
 */
export function OwnColumnCell({ def, value, onChange, disabled, placeholder, ariaLabel, className, testId }: {
  def: ColumnDef;
  value: string;
  onChange: (v: string) => void;
  disabled?: boolean;
  placeholder?: string;
  ariaLabel: string;
  className: string;
  testId?: string;
}) {
  if (def.kind === 'yesno' || def.kind === 'choice') {
    const options = def.kind === 'yesno' ? [{ v: 'yes', l: 'Yes' }, { v: 'no', l: 'No' }] : (def.choices ?? []).map((c) => ({ v: c, l: c }));
    return (
      <select value={value} onChange={(e) => onChange(e.target.value)} disabled={disabled} aria-label={ariaLabel}
        data-testid={testId} className={className}>
        <option value="">{placeholder ? `${placeholder} (kept)` : '—'}</option>
        {value && !options.some((o) => o.v === value) && <option value={value}>{value}</option>}
        {options.map((o) => <option key={o.v} value={o.v}>{o.l}</option>)}
      </select>
    );
  }
  return (
    <input type={def.kind === 'date' ? 'date' : def.kind === 'number' ? 'number' : 'text'} step={def.kind === 'number' ? 'any' : undefined}
      value={value} onChange={(e) => onChange(e.target.value)} disabled={disabled} maxLength={MAX_COLUMN_VALUE}
      placeholder={def.kind === 'date' ? undefined : placeholder} title={def.kind === 'date' && placeholder ? `Kept: ${placeholder}` : undefined}
      aria-label={ariaLabel} data-testid={testId} className={className} />
  );
}

/**
 * A record's values in the firm's own columns, on their own (a bill's: the bill itself is changed on
 * Billing). Save sends them; Esc or the backdrop closes it.
 */
export function OwnValuesDialog({ title, cols, extra, onSave, onClose }: {
  title: string;
  cols: ColumnDef[];
  extra: ExtraValues | null | undefined;
  onSave: (values: ExtraValues) => Promise<void>;
  onClose: () => void;
}) {
  const [values, setValues] = useState<ExtraValues>(() => {
    const out: ExtraValues = {};
    for (const c of cols) if (c.key) out[c.key] = extra?.[c.key] ?? '';
    return out;
  });
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !saving) onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose, saving]);

  const save = async () => {
    if (saving) return;
    setSaving(true);
    setError(null);
    try {
      await onSave(values);
    } catch (e) {
      setError(shownError(e, "Couldn't save"));
      setSaving(false);
    }
  };

  return createPortal(
    <div
      role="dialog"
      aria-modal="true"
      aria-label={title}
      onMouseDown={(e) => { if (e.target === e.currentTarget && !saving) onClose(); }}
      className="fixed inset-0 z-[60] flex items-center justify-center p-4"
      style={{ background: 'rgba(41, 38, 27, 0.35)', backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)', animation: 'fadeIn 0.18s ease-out' }}
    >
      <div
        className="list-columns-card bg-white w-full sm:max-w-md max-h-[calc(100dvh-2rem)] overflow-y-auto rounded-[22px] p-6"
        style={{ boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)' }}
      >
        <div className="flex items-start justify-between gap-3 mb-1">
          <h3 className="text-lg font-bold text-on-surface m-0">{title}</h3>
          <button type="button" onClick={onClose} className={iconBtn} aria-label="Close"><X size={18} /></button>
        </div>
        <div className="mt-4">
          <OwnColumnFields cols={cols} values={values} onChange={setValues} labelClassName="block text-xs font-semibold text-outline uppercase tracking-wider mb-1" />
        </div>
        {error && <div className="mt-3 px-3 py-2.5 rounded-xl bg-red-50 text-red-700 text-[13px] font-medium" role="alert">{error}</div>}
        <div className="flex gap-3 pt-5">
          <button type="button" onClick={onClose} disabled={saving} className="flex-1 h-11 rounded-xl bg-white border-[1.5px] border-outline-variant text-on-surface-variant text-[13px] font-semibold hover:bg-surface-container-low">
            Cancel
          </button>
          <button type="button" onClick={() => void save()} disabled={saving} className="flex-1 h-11 rounded-xl bg-primary text-white text-[13px] font-semibold hover:opacity-90 disabled:opacity-60">
            {saving ? 'Saving…' : 'Save'}
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
