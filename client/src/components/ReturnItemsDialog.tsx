import { useEffect, useMemo, useState } from 'react';
import { Loader2, Minus, Plus, Undo2, X } from 'lucide-react';
import { billApi } from '../services/billApi';
import { usePageFirmId } from '../hooks/usePageFirmId';
import { clearSaveRequestId, saveRequestId } from '../lib/saveRequestId';
import { errorMessage } from './OrderShared';
import QtyInput from './QtyInput';
import { formatQtyUnit, lineAmount, roundQty, stepQty } from '../lib/quantity';
import type { Bill } from '../types';

/** Outlined-peach button — same look as the site's other modal buttons (e.g. Record Payment). */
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

const round2 = (n: number) => Math.round(n * 100) / 100;
const rs = (n: number) => `Rs. ${n.toFixed(2)}`;
const remainingOf = (i: Bill['items'][number]) => roundQty(i.quantity - (i.returnedQuantity ?? 0));
/** A number as an exact count of millionths (amounts and quantities here have 3 decimals at most). */
const micro = (n: number) => BigInt(n.toFixed(6).replace('.', ''));
/** An amount as millionths, read at its stored 2 decimals first (toFixed(6) of a large one gives …549999). */
const microMoney = (n: number) => BigInt(Math.round(n * 100)) * 10000n;
/** a ÷ b (b > 0) to a whole number, a half rounded away from zero: BigDecimal's HALF_UP. */
const divHalfUp = (a: bigint, b: bigint) => {
  const q = (2n * (a < 0n ? -a : a) + b) / (2n * b);
  return a < 0n ? -q : q;
};

/** True when at least one line on the bill still has units that can be returned. */
// eslint-disable-next-line react-refresh/only-export-components -- a helper kept beside its component (a full reload on edit is fine)
export function hasReturnableItems(bill: Bill) {
  return bill.status === 'ACTIVE' && bill.items.some((i) => i.id != null && remainingOf(i) > 0);
}

/**
 * "Return items" — pick how many units of each bill line come back. The value
 * first reduces what is still due on the bill (and the customer's balance); any
 * remainder is refunded in Cash/UPI. Goods go back into stock unless written off.
 * Mirrors the server's calculation so the preview matches what gets saved.
 */
export default function ReturnItemsDialog({
  bill,
  onClose,
  onDone,
}: {
  bill: Bill;
  onClose: () => void;
  onDone: (updated: Bill) => void;
}) {
  const [qty, setQty] = useState<Record<number, number>>({});
  const [refundMode, setRefundMode] = useState<'CASH' | 'UPI'>('CASH');
  const [restock, setRestock] = useState(true);
  const [reason, setReason] = useState('');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const shopId = usePageFirmId();
  const scope = `sale-return:${bill.id}`;

  // A new return each time the dialog opens: never taken for a retry of an earlier one.
  useEffect(() => clearSaveRequestId(shopId, scope, true), [shopId, scope]);

  useEffect(() => {
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape' && !saving) onClose(); };
    window.addEventListener('keydown', onKey);
    return () => { document.body.style.overflow = prev; window.removeEventListener('keydown', onKey); };
  }, [onClose, saving]);

  const lines = bill.items.filter((i) => i.id != null);
  const setLineQty = (id: number, value: number, max: number) =>
    setQty((q) => ({ ...q, [id]: Math.max(0, Math.min(max, roundQty(value))) }));

  const preview = useMemo(() => {
    const units = roundQty(lines.reduce((sum, i) => sum + (qty[i.id!] ?? 0), 0));
    const subtotal = Number(bill.subtotal) || 0;
    const total = Number(bill.totalAmount) || 0;
    // The extra charges (labour, freight…) aren't goods: returning goods never gives them back, so the
    // rate leaves them out (BillService.chargesTotal: their amounts added up), in millionths.
    const charges = (bill.charges ?? []).reduce((sum, c) => sum + microMoney(Number(c.amount) || 0), 0n);
    // In exact decimals, as the server works it out: the bill's effective rate to 10 places (half up),
    // in ten-billionths.
    const factor = subtotal > 0 ? divHalfUp((microMoney(total) - charges) * 10n ** 10n, microMoney(subtotal)) : 10n ** 10n;
    // What `returned` of a line is worth back, all its returns together, in paise (half up):
    // a return credits that for all returned so far less that for the earlier returns, as the
    // server works it out (SaleReturnService.credit), so the refund shown is the one it asks for.
    const credit = (i: Bill['items'][number], returned: number) => {
      const sold = Number(i.quantity);
      if (returned <= 0 || !(sold > 0)) return 0n;
      const lineTotal = i.totalPrice != null ? Number(i.totalPrice) : lineAmount(sold, Number(i.unitPrice));
      return divHalfUp(microMoney(lineTotal) * factor * micro(Math.min(returned, sold)) * 100n, micro(sold) * 10n ** 16n);
    };
    // The goods still on the bill, never its extra charges: they aren't refunded even when every item
    // comes back (owner, 13 Nov 2026; SaleReturnService).
    const remainingNet = Math.max(0, round2(total - Number(charges) / 1_000_000 - Number(bill.returnedAmount ?? 0)));
    const allReturned = lines.every((i) => roundQty(remainingOf(i) - (qty[i.id!] ?? 0)) === 0);
    let value = Number(lines.reduce((sum, i) => {
      const before = Number(i.returnedQuantity ?? 0);
      return sum + credit(i, roundQty(before + (qty[i.id!] ?? 0))) - credit(i, before);
    }, 0n)) / 100;
    if (units > 0 && (value > remainingNet || allReturned)) value = remainingNet;
    const due = Number(bill.dueAmount) || 0;
    const dueAdjusted = round2(Math.min(value, due));
    const refund = round2(value - dueAdjusted);
    return { units, value, dueAdjusted, refund };
  }, [lines, qty, bill]);

  const returnAll = () => {
    const all: Record<number, number> = {};
    lines.forEach((i) => { all[i.id!] = remainingOf(i); });
    setQty(all);
  };

  const submit = async () => {
    setError(null);
    setSaving(true);
    try {
      const body = {
        items: lines
          .filter((i) => (qty[i.id!] ?? 0) > 0)
          .map((i) => ({ billItemId: i.id!, quantity: qty[i.id!] })),
        refundMode: preview.refund > 0 ? refundMode : undefined,
        restock,
        reason: reason.trim() || undefined,
      };
      // Sent again after a lost reply → same id → returned once.
      const res = await billApi.createReturn(bill.id, { ...body, clientRequestId: saveRequestId(shopId, scope, body, true) });
      clearSaveRequestId(shopId, scope, true);
      onDone(res.data);
    } catch (err) {
      setError(errorMessage(err, "Couldn't record the return"));
      setSaving(false);
    }
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label="Return items"
      onMouseDown={() => !saving && onClose()}
      className="overflow-y-auto"
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 60,
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        padding: 16,
        background: 'rgba(41, 38, 27, 0.35)',
        backdropFilter: 'blur(8px)',
        WebkitBackdropFilter: 'blur(8px)',
      }}
    >
      <div
        onMouseDown={(e) => e.stopPropagation()}
        className="bg-white w-full max-w-md my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
        style={{
          borderRadius: 'var(--r-xl)',
          boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)',
          padding: 20,
        }}
      >
        <div className="flex items-center justify-between mb-1">
          <h3 className="text-lg font-bold text-on-surface m-0">Return items</h3>
          <button onClick={onClose} disabled={saving} className="text-outline hover:text-on-surface" aria-label="Close">
            <X size={20} />
          </button>
        </div>
        <p className="text-xs text-outline mb-4">
          {bill.billNumber}
          {bill.customerId ? ` · ${bill.customerName}` : ' · Walk-in Customer'}
        </p>

        <div className="space-y-4">
          {/* Lines */}
          <div>
            <div className="flex items-center justify-between mb-1.5">
              <label className="text-xs font-semibold text-outline uppercase tracking-wider">Items</label>
              <button type="button" onClick={returnAll} className="text-xs font-semibold text-primary hover:underline">
                Return all
              </button>
            </div>
            <div className="rounded-xl bg-surface-container-low divide-y divide-outline-variant/30">
              {lines.map((i) => {
                const remaining = remainingOf(i);
                const value = qty[i.id!] ?? 0;
                return (
                  <div key={i.id} className={`flex items-center gap-3 px-3 py-2.5 ${remaining === 0 ? 'opacity-50' : ''}`}>
                    <div className="flex-1 min-w-0">
                      <div className="text-sm font-semibold text-on-surface truncate">{i.productName}</div>
                      <div className="text-[11px] text-outline">
                        Sold {formatQtyUnit(i.quantity, i.unit)} @ {rs(Number(i.unitPrice))}
                        {(i.returnedQuantity ?? 0) > 0 && ` · returned ${formatQtyUnit(i.returnedQuantity, i.unit)}`}
                      </div>
                    </div>
                    {remaining === 0 ? (
                      <span className="text-[11px] font-semibold text-outline shrink-0">All returned</span>
                    ) : (
                      <div className="shrink-0 inline-flex items-center rounded-xl border border-primary-fixed-dim bg-white">
                        <button
                          type="button"
                          onClick={() => setLineQty(i.id!, stepQty(value, -1), remaining)}
                          className="w-7 h-7 flex items-center justify-center text-on-surface-variant hover:text-on-surface"
                          aria-label={`Fewer ${i.productName}`}
                        >
                          <Minus size={13} />
                        </button>
                        <QtyInput
                          value={value}
                          onChange={(n) => setLineQty(i.id!, n, remaining)}
                          onFocus={(e) => e.target.select()}
                          aria-label={`Return quantity for ${i.productName}`}
                          className="w-12 text-center text-sm font-semibold text-on-surface outline-none bg-transparent"
                        />
                        <button
                          type="button"
                          onClick={() => setLineQty(i.id!, stepQty(value, 1), remaining)}
                          className="w-7 h-7 flex items-center justify-center text-on-surface-variant hover:text-on-surface"
                          aria-label={`More ${i.productName}`}
                        >
                          <Plus size={13} />
                        </button>
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          </div>

          {/* Settlement preview */}
          {preview.units > 0 && (
            <div className="rounded-xl border border-outline-variant/40 px-4 py-2.5 text-sm space-y-0.5">
              <div className="flex justify-between">
                <span className="text-on-surface-variant">Return value</span>
                <span className="font-semibold text-on-surface tabular-nums">{rs(preview.value)}</span>
              </div>
              {preview.dueAdjusted > 0 && (
                <div className="flex justify-between">
                  <span className="text-on-surface-variant">Reduces due by</span>
                  <span className="font-semibold text-amber-700 tabular-nums">{rs(preview.dueAdjusted)}</span>
                </div>
              )}
              {preview.refund > 0 && (
                <div className="flex justify-between">
                  <span className="text-on-surface-variant">Refund to customer</span>
                  <span className="font-semibold text-green-700 tabular-nums">{rs(preview.refund)}</span>
                </div>
              )}
            </div>
          )}

          {preview.refund > 0 && (
            <div>
              <label className="text-xs font-semibold text-outline uppercase tracking-wider">Refund by</label>
              <div
                className="flex gap-1 mt-1 p-1 rounded-xl"
                style={{ background: 'var(--surface-2)', border: '1px solid var(--line)' }}
              >
                {(['CASH', 'UPI'] as const).map((mode) => {
                  const active = refundMode === mode;
                  return (
                    <button
                      key={mode}
                      type="button"
                      onClick={() => setRefundMode(mode)}
                      aria-pressed={active}
                      style={{
                        flex: 1,
                        padding: '10px 8px',
                        borderRadius: 8,
                        border: 'none',
                        fontSize: 13,
                        fontWeight: 600,
                        cursor: 'pointer',
                        transition: 'background 0.15s, color 0.15s, box-shadow 0.15s',
                        background: active ? '#ffffff' : 'transparent',
                        color: active ? '#29261b' : '#56523f',
                        boxShadow: active
                          ? '0 1px 2px rgba(41, 38, 27, 0.12), 0 1px 0 rgba(41, 38, 27, 0.04)'
                          : 'none',
                      }}
                    >
                      {mode === 'CASH' ? 'Cash' : 'UPI'}
                    </button>
                  );
                })}
              </div>
            </div>
          )}

          {/* Restock switch */}
          <div className="flex items-start justify-between gap-4">
            <div>
              <div className="text-sm font-semibold text-on-surface">Put items back in stock</div>
              <p className="text-[11px] text-outline mt-0.5">
                {restock ? 'Returned units are added back to stock.' : 'Damaged or expired — written off, stock unchanged.'}
              </p>
            </div>
            <button
              type="button"
              role="switch"
              aria-checked={restock}
              aria-label="Put items back in stock"
              onClick={() => setRestock((v) => !v)}
              className={`relative shrink-0 mt-0.5 w-11 h-6 rounded-full transition-colors ${
                restock ? 'bg-primary' : 'bg-surface-container-highest'
              }`}
            >
              <span
                className={`absolute top-0.5 left-0.5 w-5 h-5 rounded-full bg-white shadow transition-transform ${
                  restock ? 'translate-x-5' : 'translate-x-0'
                }`}
              />
            </button>
          </div>

          <div>
            <label className="text-xs font-semibold text-outline uppercase tracking-wider">Reason (optional)</label>
            <input
              type="text"
              value={reason}
              maxLength={300}
              onChange={(e) => setReason(e.target.value)}
              placeholder="e.g. damaged in transit"
              className="w-full mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20"
            />
          </div>

          {error && (
            <div className="px-3 py-2 rounded-lg text-xs" style={{ background: '#fbecec', border: '1px solid #e9b6b6', color: '#8a2a2a' }}>
              {error}
            </div>
          )}

          <div className="flex gap-3 pt-2">
            <button
              type="button"
              onClick={onClose}
              disabled={saving}
              style={{ ...modalButtonLook, borderColor: '#c9c4b1', opacity: saving ? 0.55 : 1 }}
            >
              Cancel
            </button>
            <button
              type="button"
              onClick={submit}
              disabled={saving || preview.units === 0}
              style={{
                ...modalButtonLook,
                opacity: saving || preview.units === 0 ? 0.55 : 1,
                cursor: saving || preview.units === 0 ? 'not-allowed' : 'pointer',
              }}
            >
              {saving ? <Loader2 size={14} className="animate-spin" /> : <Undo2 size={14} />}
              {saving ? 'Saving…' : 'Confirm Return'}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}
