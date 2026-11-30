import { useEffect, useState } from 'react';
import { ExternalLink, History as HistoryIcon, Receipt, X } from 'lucide-react';
import { billApi } from '../services/billApi';
import type { Bill, PaymentInfo } from '../types';
import { headCell } from '../lib/adminList';
import BillHistory from './BillHistory';
import { EmptyNote } from './CustomerPanel';
import { cardClass, formatRs, savePrintLook } from './OrderShared';

/**
 * A bill's history, in its own side panel over the Bills page (`/bills?history=<id>`, from the
 * History icon on the bill's row): its Payment History (each payment, when, and who took it), then
 * everything done to the bill, oldest first, and who did it (made, edited, payments, loading and
 * delivery, returns, WhatsApp, cancelled), as the activity log records it. Both were in the bill's
 * own panel until 30 Oct 2026; that panel now shows the bill and its items only (Record Payment
 * stays there). Read with the bill (GET /bills/{id}), so whoever can open the bill sees it, fresh
 * each time the panel opens. "Open the bill" switches to the bill's panel.
 */

const dayTime = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });

const footerBtn: React.CSSProperties = { ...savePrintLook, justifyContent: 'center', width: '100%' };

/** How a payment was made, as Customers' Payment History marks it. */
const MODE_CHIP: Record<string, string> = {
  CASH: 'bg-emerald-50 text-emerald-700',
  UPI: 'bg-purple-50 text-purple-700',
  CARD: 'bg-blue-50 text-blue-700',
  BANK_TRANSFER: 'bg-blue-50 text-blue-700',
};
const modeLabel = (mode: string) => (mode === 'BANK_TRANSFER' ? 'Bank' : mode);

export default function BillHistoryPanel({ billId, listed, onOpenBill, onClose }: {
  billId: number;
  /** The bill as the Bills list has it: its number, customer and date show until it's read. */
  listed: Pick<Bill, 'billNumber' | 'customerName' | 'createdAt'> | null;
  onOpenBill: () => void;
  onClose: () => void;
}) {
  // The bill with its history: undefined while it's read, null if it couldn't be.
  const [read, setRead] = useState<Bill | null | undefined>(undefined);
  const bill = read ?? listed;
  const history = read?.history ?? [];

  useEffect(() => {
    let live = true;
    billApi.getById(billId)
      .then((res) => { if (live) setRead(res.data); })
      .catch(() => { if (live) setRead(null); });
    return () => { live = false; };
  }, [billId]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  return (
    <div className="fixed inset-0 z-50">
      <div className="absolute inset-0 bg-black/40 backdrop-blur-sm" onClick={onClose} />
      <div
        role="dialog"
        aria-modal="true"
        aria-label={bill ? `History of bill ${bill.billNumber}` : 'Bill history'}
        className="absolute right-0 top-0 h-full w-full sm:max-w-[440px] bg-surface flex flex-col animate-[slideIn_0.25s_ease-out]"
      >
        {/* Top bar: what this is, the bill's number, its customer and date, and Close */}
        <div className="bg-white px-4 sm:px-6 py-4 flex items-start justify-between gap-3 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="min-w-0">
            <div className={headCell}>Bill history</div>
            {bill ? (
              <>
                <h3 className="mt-0.5 text-lg font-extrabold text-on-surface tracking-tight break-all">#{bill.billNumber}</h3>
                <div className="mt-0.5 text-xs text-outline break-words">
                  <span className="font-semibold text-on-surface-variant">{bill.customerName ?? 'Walk-in Customer'}</span>
                  <span> · {dayTime(bill.createdAt)}</span>
                </div>
              </>
            ) : read === null ? (
              <h3 className="mt-0.5 text-lg font-extrabold text-on-surface tracking-tight">Bill</h3>
            ) : (
              <>
                <div className="sk h-6 w-36 mt-1" />
                <div className="sk h-3 w-48 mt-1.5" />
              </>
            )}
          </div>
          <button type="button" onClick={onClose} aria-label="Close" className="shrink-0 text-outline hover:text-on-surface transition-colors">
            <X size={20} />
          </button>
        </div>

        <div className="flex-1 overflow-y-auto px-5 py-5 space-y-3">
          {read === undefined ? (
            /* While it's read: the timeline's card with a few placeholder entries */
            <div className={`${cardClass} overflow-hidden`}>
              <div className="px-5 py-3.5"><div className="sk h-4 w-28" /></div>
              <div className="px-5 py-4 border-t border-surface-container-low space-y-4">
                {[0, 1, 2, 3].map((i) => (
                  <div key={i} className="flex items-start gap-3">
                    <div className="sk w-[11px] h-[11px] rounded-full mt-1 shrink-0" />
                    <div className="flex-1 min-w-0">
                      <div className="flex justify-between gap-3">
                        <div className="sk h-4 w-48" />
                        <div className="sk h-3 w-16" />
                      </div>
                      <div className="sk h-3 w-32 mt-1.5" />
                    </div>
                  </div>
                ))}
              </div>
            </div>
          ) : read === null ? (
            <EmptyNote icon={<Receipt size={28} />} text="Couldn't open this bill. It may have been deleted." />
          ) : (
            <>
              <PaymentHistoryCard payments={read.payments ?? []} />
              {history.length === 0 ? (
                <EmptyNote icon={<HistoryIcon size={28} />} text="Nothing recorded for this bill yet" />
              ) : (
                <div className={`${cardClass} overflow-hidden`} data-testid="bill-history">
                  <div className="flex items-center gap-2 min-w-0 px-5 py-3.5">
                    <span className="text-sm font-semibold text-on-surface">Timeline</span>
                    <span className="text-[11px] text-outline">· {history.length} {history.length === 1 ? 'entry' : 'entries'}</span>
                  </div>
                  <div className="px-5 py-4 border-t border-surface-container-low">
                    <BillHistory history={history} />
                  </div>
                </div>
              )}
            </>
          )}
        </div>

        {read !== null && (
          <div className="px-5 sm:px-6 py-4 bg-white border-t border-outline-variant/40">
            <button type="button" onClick={onOpenBill} style={footerBtn}>
              <ExternalLink size={14} /> Open the bill
            </button>
          </div>
        )}
      </div>
    </div>
  );
}

/**
 * The bill's Payment History (moved from the bill's panel, 30 Oct 2026): each payment's amount,
 * when and who took it, and how it was paid. Shown even when there are none.
 */
function PaymentHistoryCard({ payments }: { payments: PaymentInfo[] }) {
  return (
    <div className={`${cardClass} overflow-hidden`} data-testid="bill-payments">
      <div className="flex items-center gap-2 min-w-0 px-5 py-3.5">
        <span className="text-sm font-semibold text-on-surface">Payment History</span>
        <span className="text-[11px] text-outline">· {payments.length} {payments.length === 1 ? 'payment' : 'payments'}</span>
      </div>
      {payments.length === 0 ? (
        <div className="px-5 py-4 border-t border-surface-container-low text-sm text-outline">No payments recorded</div>
      ) : (
        payments.map((p, i) => (
          <div key={p.id ?? i} className="px-5 py-3 border-t border-surface-container-low flex items-center justify-between gap-3">
            <div className="min-w-0">
              <div className="text-sm font-extrabold text-on-surface tabular-nums">{formatRs(Number(p.amount ?? 0))}</div>
              {/* When, then who took it (a long name wraps, never cut). */}
              <div className="text-xs text-on-surface-variant mt-0.5 break-words">
                {dayTime(p.paidAt)}
                {p.receivedByName && <><span className="mx-1">·</span>Received by {p.receivedByName}</>}
              </div>
            </div>
            <span className={`shrink-0 text-[11px] font-semibold px-2.5 py-1 rounded-lg ${MODE_CHIP[p.paymentMode] ?? 'bg-surface-container-high text-on-surface-variant'}`}>
              {modeLabel(p.paymentMode)}
            </span>
          </div>
        ))
      )}
    </div>
  );
}
