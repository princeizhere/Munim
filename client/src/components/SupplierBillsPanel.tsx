import { useEffect, useState } from 'react';
import { ChevronDown, FileText } from 'lucide-react';
import { purchaseApi, type Purchase } from '../services/inventoryApi';
import { cardClass, errorMessage, formatRs as rs, LoadFailed } from './OrderShared';
import { PanelTotal, PanelTotals, SidePanel } from './CustomerPanel';
import { formatQtyUnit } from '../lib/quantity';
import type { Supplier } from '../types';

/** Bills read at a time; "Show more" reads the next ones. */
const PAGE = 20;

const day = (iso: string) => new Date(iso).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' });

/**
 * A supplier's bills, in a side panel like Payment History (a centred modal until 8 Nov 2026): every
 * purchase from them, newest first, a page at a time. Each shows the day it was bought, the supplier's
 * bill number and what it came to; opened, its lines. Purchases come in through the Inventory import
 * (the Purchases page was removed on 8 Nov 2026).
 */
export default function SupplierBillsPanel({ supplier, onClose }: { supplier: Supplier; onClose: () => void }) {
  const [bills, setBills] = useState<Purchase[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [error, setError] = useState<string | null>(null);
  /** The bill whose lines are open. */
  const [open, setOpen] = useState<number | null>(null);
  /** Bumped by Retry. */
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const ctrl = new AbortController();
    setLoading(true);
    setError(null);
    purchaseApi.getAll(0, PAGE, { supplierId: supplier.id }, ctrl.signal)
      .then((res) => {
        setBills(res.data.content);
        setTotal(res.data.totalElements);
      })
      .catch((err) => { if (!ctrl.signal.aborted) setError(errorMessage(err, "Couldn't load the bills")); })
      .finally(() => { if (!ctrl.signal.aborted) setLoading(false); });
    return () => ctrl.abort();
  }, [supplier.id, attempt]);

  // Esc closes it.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  /** The next page, added under the bills shown (a bill already shown isn't added twice). */
  const showMore = async () => {
    if (loadingMore) return;
    setLoadingMore(true);
    try {
      const res = await purchaseApi.getAll(Math.floor(bills.length / PAGE), PAGE, { supplierId: supplier.id });
      setBills((prev) => {
        const seen = new Set(prev.map((b) => b.id));
        return [...prev, ...res.data.content.filter((b) => !seen.has(b.id))];
      });
      setTotal(res.data.totalElements);
    } catch (err) {
      setError(errorMessage(err, "Couldn't load more bills"));
    } finally {
      setLoadingMore(false);
    }
  };

  return (
    <SidePanel title="Bills" onClose={onClose}>
      {/* The supplier, how many bills and what they owe */}
      <div className="bg-white mx-5 mt-5 rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
        <div className="mb-4 min-w-0">
          <div className="text-sm font-semibold text-on-surface truncate">{supplier.name}</div>
          {supplier.company && <div className="text-[11px] text-outline truncate">{supplier.company}</div>}
        </div>
        <PanelTotals>
          <PanelTotal label="Bills">{loading ? <span className="sk inline-block h-4 w-8 align-middle" /> : total}</PanelTotal>
          <PanelTotal label="Total Due" valueClass={supplier.totalDue > 0 ? 'text-red-500' : 'text-on-surface'}>
            {rs(supplier.totalDue)}
          </PanelTotal>
        </PanelTotals>
      </div>

      {/* The bills, newest first */}
      <div className="flex-1 overflow-y-auto px-5 py-4 space-y-3" data-testid="supplier-bills">
        {loading ? (
          Array.from({ length: 4 }).map((_, i) => (
            <div key={i} className={`${cardClass} px-5 py-3.5 flex items-center justify-between gap-3`}>
              <div><div className="sk h-4 w-28" /><div className="sk h-3 w-40 mt-1.5" /></div>
              <div className="sk h-4 w-20" />
            </div>
          ))
        ) : error && bills.length === 0 ? (
          <div className={cardClass}>
            <LoadFailed className="px-5 py-10" text={error} onRetry={() => setAttempt((a) => a + 1)} />
          </div>
        ) : bills.length === 0 ? (
          <div className="py-16 text-center">
            <FileText size={28} className="mx-auto text-outline/30 mb-2" />
            <div className="text-sm text-outline">No bills from this supplier yet</div>
            <div className="text-xs text-outline mt-1">A supplier's bill added through the Inventory import shows here.</div>
          </div>
        ) : (
          <>
            {bills.map((b) => {
              const cancelled = b.status === 'CANCELLED';
              const isOpen = open === b.id;
              return (
                <div key={b.id} className={`${cardClass} overflow-hidden ${cancelled ? 'opacity-60' : ''}`} data-testid="supplier-bill">
                  <button
                    type="button"
                    onClick={() => setOpen(isOpen ? null : b.id)}
                    aria-expanded={isOpen}
                    className="w-full flex items-center justify-between gap-3 px-5 py-3.5 text-left hover:bg-surface-container-low/50 transition-colors"
                  >
                    <div className="flex items-start gap-2 min-w-0">
                      <ChevronDown size={14} className={`mt-1 shrink-0 text-outline transition-transform duration-200 ${isOpen ? '' : '-rotate-90'}`} />
                      <div className="min-w-0">
                        <div className={`text-sm font-semibold text-on-surface ${cancelled ? 'line-through' : ''}`}>{day(b.purchasedAt)}</div>
                        <div className="text-xs text-outline truncate">
                          {b.supplierReference ? `Bill ${b.supplierReference}` : b.purchaseNumber ? `Purchase ${b.purchaseNumber}` : 'No bill number'}
                          {' · '}{b.items.length} item{b.items.length === 1 ? '' : 's'}
                          {b.warehouseName ? ` · ${b.warehouseName}` : ''}
                        </div>
                      </div>
                    </div>
                    <div className="text-right shrink-0">
                      <div className={`text-sm font-bold text-on-surface ${cancelled ? 'line-through' : ''}`}>{rs(b.totalAmount)}</div>
                      {cancelled ? (
                        <div className="text-[11px] font-semibold text-outline">Cancelled</div>
                      ) : b.dueAmount > 0 ? (
                        <div className="text-[11px] font-semibold text-red-500">Due {rs(b.dueAmount)}</div>
                      ) : (
                        <div className="text-[11px] font-semibold text-emerald-700">Paid</div>
                      )}
                    </div>
                  </button>
                  {isOpen && (
                    <div className="border-t border-surface-container-low px-5 py-2">
                      {b.items.map((it) => (
                        <div key={it.id} className="flex items-baseline justify-between gap-3 py-1.5 text-xs">
                          <div className="min-w-0">
                            <div className="text-on-surface font-medium truncate">{it.productName}</div>
                            <div className="text-outline">{formatQtyUnit(it.quantity, it.unit)} × {rs(it.costPrice)}</div>
                          </div>
                          <div className="text-on-surface font-semibold shrink-0">{rs(it.totalPrice)}</div>
                        </div>
                      ))}
                      {b.otherCharges != null && b.otherCharges !== 0 && (
                        <div className="flex items-baseline justify-between gap-3 py-1.5 text-xs">
                          <div className="text-outline">Other charges (carting, tax, round-off)</div>
                          <div className="text-on-surface font-semibold shrink-0">{b.otherCharges < 0 ? '−' : ''}{rs(Math.abs(b.otherCharges))}</div>
                        </div>
                      )}
                      <div className="flex justify-between gap-3 pt-2 mt-1 border-t border-surface-container-low text-xs">
                        <span className="text-outline">Paid {rs(b.paidAmount)}{b.createdByName ? ` · added by ${b.createdByName}` : ''}</span>
                        {b.notes && <span className="text-outline italic truncate">"{b.notes}"</span>}
                      </div>
                    </div>
                  )}
                </div>
              );
            })}
            {bills.length < total && (
              <button
                type="button"
                onClick={() => void showMore()}
                disabled={loadingMore}
                className="w-full py-2.5 text-sm font-semibold text-primary hover:underline disabled:opacity-60"
              >
                {loadingMore ? 'Loading…' : `Show more (${total - bills.length} more)`}
              </button>
            )}
            {error && <div role="alert" className="text-xs text-red-600 text-center">{error}</div>}
          </>
        )}
      </div>
    </SidePanel>
  );
}
