import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { ChevronRight, Receipt } from 'lucide-react';
import { customerApi, type CustomerBill, type CustomerBillHistory as BillHistory } from '../services/customerApi';
import type { Customer } from '../types';
import { rs } from '../lib/payments';
import { billPath, type BillLinkState } from '../lib/bills';
import { formatRs, savePrintLook } from './OrderShared';
import { CustomerCard, EmptyNote, MonthCard, MonthCardsSkeleton, PanelTotal, PanelTotals, SidePanel, TotalDue } from './CustomerPanel';
import OpeningDuesList from './OpeningDuesList';

/**
 * A customer's Bill History on the Customers page, next to Payment History and like it: the
 * customer with how many bills they have, what they were billed (cancelled bills left out) and
 * their total due, then their bills by month, newest first, each month closed until it's opened
 * (its bills are read then). Each bill shows its number, when it was made and by whom, its total,
 * and whether it's paid, still due or cancelled; View bill opens it in the Bills page's side panel.
 * Above them, the customer's opening dues (from Import Dues or Add Due, owner 25 Nov 2026: what they
 * owe is seen here, and Payment History is the payments alone). They aren't sales bills, so there's
 * no bill to open; the Owner and a Manager can edit or delete one.
 */
export default function CustomerBillHistory({ customer, onClose, canCorrectDues = false, onDuesChanged }: {
  customer: Customer;
  onClose: () => void;
  /** The Owner and a Manager (DUES_CORRECT): an opening due can be edited or deleted. */
  canCorrectDues?: boolean;
  /** An opening due was edited or deleted: the page reads the customer again. */
  onDuesChanged?: () => void;
}) {
  const navigate = useNavigate();
  // Undefined while it loads; null if it couldn't be read.
  const [history, setHistory] = useState<BillHistory | null | undefined>(undefined);
  const [open, setOpen] = useState<Set<string>>(new Set());
  // Each opened month's bills, read once: undefined while they load, null if they couldn't be.
  const [bills, setBills] = useState<Record<string, CustomerBill[] | null | undefined>>({});

  useEffect(() => {
    let live = true;
    customerApi.getBillHistory(customer.id)
      .then((res) => { if (live) setHistory(res.data); })
      .catch(() => { if (live) setHistory(null); });
    return () => { live = false; };
  }, [customer.id]);

  const readMonth = (month: string) => {
    setBills((b) => ({ ...b, [month]: undefined }));
    customerApi.getBillsIn(customer.id, month)
      .then((res) => setBills((b) => ({ ...b, [month]: res.data })))
      .catch(() => setBills((b) => ({ ...b, [month]: null })));
  };

  const toggle = (month: string) => {
    const opening = !open.has(month);
    setOpen((prev) => {
      const next = new Set(prev);
      if (opening) next.add(month);
      else next.delete(month);
      return next;
    });
    if (opening && (!(month in bills) || bills[month] === null)) readMonth(month);
  };

  // In the Bills page's panel, with "Back to Customers"; the browser's Back comes back here too.
  const viewBill = (id: number) => navigate(billPath(id), { state: { from: 'Customers' } satisfies BillLinkState });

  return (
    <SidePanel title="Bill History" onClose={onClose}>
      <CustomerCard customer={customer}>
        {history !== undefined && (
          <PanelTotals>
            {history && (
              <>
                <PanelTotal label="Bills">
                  {history.count}
                  {history.cancelled > 0 && (
                    <span className="ml-1.5 text-[11px] font-semibold text-outline">({history.cancelled} cancelled)</span>
                  )}
                </PanelTotal>
                <PanelTotal label="Total Billed">{formatRs(history.totalBilled)}</PanelTotal>
              </>
            )}
            <TotalDue customer={customer} />
          </PanelTotals>
        )}
      </CustomerCard>

      {/* Opening dues first (nothing when there are none), then bills by month, newest first; every month starts closed. */}
      <div className="flex-1 overflow-y-auto px-5 py-4 space-y-3">
        <OpeningDuesList customerId={customer.id} canCorrect={canCorrectDues} onChanged={onDuesChanged} />
        {history === undefined ? (
          <MonthCardsSkeleton />
        ) : history === null ? (
          <EmptyNote icon={<Receipt size={28} />} text="Couldn't load the bills. Close and try again." />
        ) : history.months.length === 0 ? (
          <EmptyNote icon={<Receipt size={28} />} text="No bills yet." />
        ) : (
          history.months.map((m) => (
            <MonthCard
              key={m.month}
              label={monthLabel(m.month)}
              count={`${m.count} bill${m.count === 1 ? '' : 's'}`}
              total={m.total}
              open={open.has(m.month)}
              onToggle={() => toggle(m.month)}
            >
              <MonthBills bills={bills[m.month]} onRetry={() => readMonth(m.month)} onView={viewBill} />
            </MonthCard>
          ))
        )}
      </div>
    </SidePanel>
  );
}

/** "2026-10" → "October 2026". */
function monthLabel(month: string) {
  const [y, m] = month.split('-').map(Number);
  return new Date(y, m - 1, 1).toLocaleDateString('en-IN', { month: 'long', year: 'numeric' });
}

const madeAt = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });

/** An open month's bills: two placeholder rows while they load, a retry if they couldn't be read. */
function MonthBills({ bills, onRetry, onView }: {
  bills: CustomerBill[] | null | undefined;
  onRetry: () => void;
  onView: (id: number) => void;
}) {
  if (bills === undefined) {
    return (
      <>
        {[0, 1].map((i) => (
          <div key={i} className="px-5 py-3 border-t border-surface-container-low flex items-center justify-between">
            <div>
              <div className="sk h-4 w-24" />
              <div className="sk h-3 w-36 mt-1.5" />
            </div>
            <div className="sk h-6 w-20 rounded-lg" />
          </div>
        ))}
      </>
    );
  }
  if (bills === null) {
    return (
      <div className="px-5 py-3 border-t border-surface-container-low text-xs text-red-600">
        Couldn't load these bills.{' '}
        <button type="button" onClick={onRetry} className="font-semibold underline">Try again</button>
      </div>
    );
  }
  if (bills.length === 0) {
    return <div className="px-5 py-3 border-t border-surface-container-low text-xs text-outline">No bills this month.</div>;
  }
  return <>{bills.map((b) => <BillRow key={b.id} bill={b} onView={() => onView(b.id)} />)}</>;
}

/** One bill: total, number, when and by whom on the left; paid, due or cancelled and View bill on the right. */
function BillRow({ bill, onView }: { bill: CustomerBill; onView: () => void }) {
  const cancelled = bill.status !== 'ACTIVE';
  const [status, tone] = cancelled
    ? ['Cancelled', 'bg-red-50 text-red-600']
    : bill.dueAmount > 0
      ? [`Due ${rs(bill.dueAmount)}`, 'bg-amber-50 text-amber-700']
      : ['Paid', 'bg-emerald-50 text-emerald-700'];
  const returned = bill.returnedAmount ?? 0;
  return (
    <div data-testid="bill-row" className="px-5 py-3 border-t border-surface-container-low">
      <div className="flex items-center justify-between gap-3">
        <div className="min-w-0">
          {/* A cancelled bill is struck through: it's not in the totals. */}
          <div className={`text-sm font-extrabold ${cancelled ? 'text-outline line-through' : 'text-on-surface'}`}>
            {formatRs(bill.totalAmount)}
          </div>
          <div className="text-xs font-semibold text-primary mt-0.5 truncate">#{bill.billNumber}</div>
          <div className="text-xs text-on-surface-variant mt-0.5">
            {madeAt(bill.createdAt)}
            {bill.createdByName && <> · by {bill.createdByName}</>}
            {returned > 0 && <> · {rs(returned)} returned</>}
          </div>
        </div>
        <div className="flex flex-col items-end gap-1.5 shrink-0">
          <span className={`text-[11px] font-semibold px-2.5 py-1 rounded-lg ${tone}`}>{status}</span>
          <button
            type="button"
            onClick={onView}
            style={{ ...savePrintLook, padding: '5px 10px', fontSize: 12, borderRadius: 10, gap: 4 }}
          >
            View bill
            <ChevronRight size={13} />
          </button>
        </div>
      </div>
    </div>
  );
}
