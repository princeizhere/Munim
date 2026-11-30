import { useEffect, useState } from 'react';
import { ArrowRight, ArrowRightLeft, Loader2, Search, X } from 'lucide-react';
import SelectMenu from './SelectMenu';
import { inventoryApi, type GodownStockRow } from '../services/inventoryApi';
import type { Warehouse } from '../services/warehouseApi';
import { usePageFirmId } from '../hooks/usePageFirmId';
import { useLatestRequest } from '../hooks/useLatestRequest';
import { clearSaveRequestId, saveRequestId } from '../lib/saveRequestId';
import { errorMessage } from './OrderShared';
import QtyInput from './QtyInput';
import { formatQty, formatQtyTotal, qtyTotals, roundQty } from '../lib/quantity';

/** Products listed at a time; "Show more" asks for the next ones. */
const PAGE = 20;

/** Outlined-peach button — same look as the site's other modal buttons. */
const modalButtonLook: React.CSSProperties = {
  backgroundColor: '#ffffff',
  border: '1.5px solid #e9bfa8',
  color: '#56523f',
  borderRadius: 12,
  padding: '12px 16px',
  fontSize: 13,
  fontWeight: 600,
  boxShadow: '0 1px 2px rgba(41, 38, 27, 0.04)',
  display: 'inline-flex',
  alignItems: 'center',
  justifyContent: 'center',
  gap: 8,
  flex: 1,
  cursor: 'pointer',
  transition: 'background 0.15s, border-color 0.15s, color 0.15s',
  whiteSpace: 'nowrap',
  fontFamily: 'inherit',
  outline: 'none',
};

const selectClass =
  'w-full px-3 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface focus:ring-2 focus:ring-primary/20 cursor-pointer';

/**
 * Transfer Stock — move goods from one warehouse to another. Lists the products
 * the source warehouse holds, a page at a time from the server and found by name
 * there; enter how many of each to move. Quantities can't exceed what the source
 * has (the server enforces it too).
 */
export default function TransferStockDialog({
  warehouses,
  onClose,
  onDone,
}: {
  warehouses: Warehouse[];
  onClose: () => void;
  /** After the transfer: what was moved, so the page can update its counts without a reload. */
  onDone: (message: string, moved: { fromWarehouseId: number; toWarehouseId: number; items: { productId: number; quantity: number }[] }) => void;
}) {
  const active = warehouses.filter((w) => w.active);
  const [fromId, setFromId] = useState<number>(active.find((w) => w.isDefault)?.id ?? active[0]?.id);
  const [toId, setToId] = useState<number>(active.find((w) => w.id !== fromId)?.id ?? active[0]?.id);
  const [qty, setQty] = useState<Record<number, number>>({});
  // The products a quantity was typed for (their units), kept while the search changes.
  const [picked, setPicked] = useState<Record<number, GodownStockRow>>({});
  const [query, setQuery] = useState('');
  const [q, setQ] = useState('');
  // What the source warehouse holds, for the warehouse and search in `key` (another key: still loading).
  const [list, setList] = useState<{ key: string; rows: GodownStockRow[]; total: number } | null>(null);
  const listKey = `${fromId}|${q}`;
  const found = list?.key === listKey ? list : null;
  const [loadingMore, setLoadingMore] = useState(false);
  const nextRead = useLatestRequest();
  const [note, setNote] = useState('');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const shopId = usePageFirmId();

  // A new transfer each time the dialog opens: never taken for a retry of an earlier one.
  useEffect(() => clearSaveRequestId(shopId, 'stock-transfer', true), [shopId]);

  useEffect(() => {
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !saving) onClose(); };
    window.addEventListener('keydown', onKey);
    return () => { document.body.style.overflow = prev; window.removeEventListener('keydown', onKey); };
  }, [onClose, saving]);

  const changeFrom = (id: number) => {
    setFromId(id);
    setQty({});
    setPicked({});
    if (id === toId) setToId(active.find((w) => w.id !== id)?.id ?? id);
  };

  useEffect(() => {
    const t = setTimeout(() => setQ(query.trim()), 300);
    return () => clearTimeout(t);
  }, [query]);

  // The first page of what the source warehouse actually holds, by name (the search a moment after typing stops).
  useEffect(() => {
    const signal = nextRead();
    const key = `${fromId}|${q}`;
    inventoryApi.getStockIn(fromId, { q: q || undefined, inStock: true, page: 0, size: PAGE }, signal)
      .then((r) => { if (!signal.aborted) setList({ key, rows: r.data.content, total: r.data.totalElements }); })
      .catch((err) => {
        if (signal.aborted) return;
        setList({ key, rows: [], total: 0 });
        setError(errorMessage(err, "Couldn't load the stock"));
      });
  }, [fromId, q, nextRead]);

  const showMore = () => {
    if (!found || loadingMore) return;
    const signal = nextRead();
    setLoadingMore(true);
    inventoryApi.getStockIn(fromId, { q: q || undefined, inStock: true, page: Math.floor(found.rows.length / PAGE), size: PAGE }, signal)
      .then((r) => {
        if (signal.aborted) return;
        setList((f) => f && {
          ...f,
          rows: [...f.rows, ...r.data.content.filter((x) => !f.rows.some((y) => y.id === x.id))],
          total: r.data.totalElements,
        });
      })
      .catch((err) => { if (!signal.aborted) setError(errorMessage(err, "Couldn't load the stock")); })
      // Also when a new search took over: its button is free again.
      .finally(() => setLoadingMore(false));
  };

  const lines = Object.entries(qty).filter(([, n]) => n > 0);
  const moving = lines.map(([id, n]) => ({ quantity: n, unit: picked[Number(id)]?.unit ?? undefined }));
  const movingTotals = qtyTotals(moving);
  const fromName = active.find((w) => w.id === fromId)?.name ?? '';
  const toName = active.find((w) => w.id === toId)?.name ?? '';

  const submit = async () => {
    if (lines.length === 0 || fromId === toId) return;
    setSaving(true);
    setError(null);
    try {
      const body = {
        fromWarehouseId: fromId,
        toWarehouseId: toId,
        items: lines.map(([id, n]) => ({ productId: Number(id), quantity: n })),
        note: note.trim() || undefined,
      };
      // Sent again after a lost reply → same id → moved once.
      await inventoryApi.transfer({ ...body, clientRequestId: saveRequestId(shopId, 'stock-transfer', body, true) });
      clearSaveRequestId(shopId, 'stock-transfer', true);
      onDone(`Moved ${formatQtyTotal(moving)} from ${fromName} to ${toName}`, body);
    } catch (err) {
      setError(errorMessage(err, "Couldn't transfer stock"));
      setSaving(false);
    }
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label="Transfer stock"
      onMouseDown={() => !saving && onClose()}
      className="overflow-y-auto"
      style={{
        position: 'fixed', inset: 0, zIndex: 50, display: 'flex', alignItems: 'center', justifyContent: 'center',
        padding: 16, background: 'rgba(41, 38, 27, 0.35)', backdropFilter: 'blur(8px)', WebkitBackdropFilter: 'blur(8px)',
      }}
    >
      <div
        onMouseDown={(e) => e.stopPropagation()}
        className="bg-white w-full max-w-md my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
        style={{ borderRadius: 'var(--r-xl)', boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)', padding: 20 }}
      >
        <div className="flex items-center justify-between mb-5">
          <h3 className="text-lg font-bold text-on-surface m-0">Transfer Stock</h3>
          <button onClick={onClose} disabled={saving} className="text-outline hover:text-on-surface" aria-label="Close"><X size={20} /></button>
        </div>

        <div className="space-y-4">
          <div className="grid grid-cols-[1fr_auto_1fr] items-end gap-2">
            <div>
              <label className="text-xs font-semibold text-outline uppercase tracking-wider">From</label>
              <div className="mt-1">
                <SelectMenu
                  value={String(fromId)}
                  options={active.map((w) => ({ value: String(w.id), label: w.name }))}
                  onChange={(v) => changeFrom(Number(v))}
                  buttonClassName={selectClass}
                  ariaLabel="Transfer from"
                />
              </div>
            </div>
            <ArrowRight size={16} className="mb-3 text-outline" />
            <div>
              <label className="text-xs font-semibold text-outline uppercase tracking-wider">To</label>
              <div className="mt-1">
                <SelectMenu
                  value={String(toId)}
                  options={active.filter((w) => w.id !== fromId).map((w) => ({ value: String(w.id), label: w.name }))}
                  onChange={(v) => setToId(Number(v))}
                  buttonClassName={selectClass}
                  ariaLabel="Transfer to"
                />
              </div>
            </div>
          </div>

          <div>
            <label className="text-xs font-semibold text-outline uppercase tracking-wider">Products in {fromName}</label>
            <div className="relative mt-1 mb-2">
              <Search size={14} className="absolute left-3 top-1/2 -translate-y-1/2 text-outline" />
              <input
                type="text"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder="Search products…"
                className="w-full pl-9 pr-3 py-2 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
              />
            </div>
            <div className="max-h-64 overflow-y-auto rounded-xl bg-surface-container-low divide-y divide-outline-variant/30">
              {found == null ? (
                <div className="px-3 py-6 flex justify-center text-outline"><Loader2 size={16} className="animate-spin" /></div>
              ) : found.rows.length === 0 ? (
                <div className="px-3 py-6 text-center text-xs text-outline">
                  {q ? 'No matching products' : `${fromName} has no stock to move`}
                </div>
              ) : (
                <>
                  {found.rows.map((p) => (
                    <div key={p.id} className="flex items-center gap-3 px-3 py-2">
                      <div className="flex-1 min-w-0">
                        <div className="text-sm font-semibold text-on-surface truncate">{p.name}</div>
                        <div className="text-[11px] text-outline">{formatQty(p.quantity)} available</div>
                      </div>
                      <QtyInput
                        value={qty[p.id] ?? 0}
                        blankZero
                        placeholder="0"
                        onChange={(n) => {
                          setQty((prev) => ({ ...prev, [p.id]: Math.min(n, roundQty(p.quantity)) }));
                          setPicked((prev) => ({ ...prev, [p.id]: p }));
                        }}
                        aria-label={`Quantity of ${p.name} to move`}
                        className="w-16 px-2 py-1.5 text-center text-sm font-semibold bg-white rounded-lg border border-outline-variant/60 outline-none focus:ring-2 focus:ring-primary/20"
                      />
                    </div>
                  ))}
                  {found.rows.length < found.total && (
                    <button type="button" onClick={showMore} disabled={loadingMore}
                      className="w-full px-3 py-2.5 text-xs font-semibold text-primary hover:underline disabled:opacity-60">
                      {loadingMore ? 'Loading…' : `Show more (${found.total - found.rows.length} more)`}
                    </button>
                  )}
                </>
              )}
            </div>
          </div>

          <div>
            <label className="text-xs font-semibold text-outline uppercase tracking-wider">Note (optional)</label>
            <input
              type="text"
              value={note}
              maxLength={200}
              onChange={(e) => setNote(e.target.value)}
              placeholder="e.g. Diwali stock for the shop counter"
              className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
            />
          </div>

          {error && (
            <div className="px-3 py-2 rounded-lg text-xs" style={{ background: '#fbecec', border: '1px solid #e9b6b6', color: '#8a2a2a' }}>
              {error}
            </div>
          )}

          <div className="flex gap-3 pt-2">
            <button type="button" onClick={onClose} disabled={saving} style={{ ...modalButtonLook, borderColor: '#c9c4b1' }}>
              Cancel
            </button>
            <button
              type="button"
              onClick={submit}
              disabled={saving || lines.length === 0 || fromId === toId}
              style={{ ...modalButtonLook, opacity: saving || lines.length === 0 ? 0.55 : 1, cursor: saving || lines.length === 0 ? 'not-allowed' : 'pointer' }}
            >
              {saving ? <Loader2 size={14} className="animate-spin" /> : <ArrowRightLeft size={14} />}
              {/* Several units don't fit on the button: their products are counted instead. */}
              {lines.length === 0 ? 'Transfer'
                : movingTotals.length === 1 ? `Transfer ${movingTotals[0]}` : `Transfer ${lines.length} products`}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
