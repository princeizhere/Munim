import { useEffect, useRef, useState, type ReactNode } from 'react';
import { ArrowLeft, CheckCircle, Search, Trash2, Undo2 } from 'lucide-react';
import { billApi, type DeletedBill, type DeletedBillCopy, type DeletedBillRow } from '../services/billApi';
import { formatQty } from '../lib/quantity';
import BillHistory from './BillHistory';
import { cardClass, formatRs } from './OrderShared';
import { EmptyNote, SidePanel } from './CustomerPanel';
import TablePager from './TablePager';

/**
 * Deleted Bills on the Bills page, for those who may delete bills (Owner and Manager): the firm's
 * deleted bills, newest first, found by bill number or customer, a page at a time from the server
 * with the tables' pager under them (10 a page to start, 10/15/20, Previous / Next; a new search
 * starts at page 1). Each says who deleted it and when, and who made it. Opening one shows the whole
 * bill as it was, read-only and laid out like an open bill: the customer, the items, the totals,
 * each payment and return and who took it, who deleted it, when and why, and its history. Nothing on
 * it can be changed, printed or shared.
 */

const day = (iso: string) => new Date(iso).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' });
const dayTime = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });
const money = (n: number | null | undefined) => formatRs(Number(n ?? 0));
const MODES: Record<string, string> = { CASH: 'Cash', UPI: 'UPI', CARD: 'Card' };

/** One page from the server, for the search, page and page size in `key`. */
interface Loaded {
  key: string;
  q: string;
  rows: DeletedBillRow[];
  total: number;
}

export default function DeletedBills({ onClose }: { onClose: () => void }) {
  const [query, setQuery] = useState('');
  // The search in use: what was typed, a moment after typing stops.
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(1);
  const [perPage, setPerPage] = useState(10);
  // The page last read (kept while the next one loads, for the pager), and the one that failed.
  const [list, setList] = useState<Loaded | null>(null);
  const [failedKey, setFailedKey] = useState<string | null>(null);
  // Bumped by Try again: the same page is read again.
  const [tries, setTries] = useState(0);
  const [openId, setOpenId] = useState<number | null>(null);
  // Only the newest request's answer is shown (a search typed while a page loads).
  const latest = useRef(0);
  const scrollRef = useRef<HTMLDivElement>(null);

  // A new search, a moment after typing stops, starts at page 1.
  useEffect(() => {
    const t = setTimeout(() => {
      setSearch(query);
      setPage(1);
    }, query.trim() ? 300 : 0);
    return () => clearTimeout(t);
  }, [query]);

  // The page asked for, from the server, each time the search, the page or its size changes.
  const key = `${search}|${page}|${perPage}|${tries}`;
  useEffect(() => {
    const mine = ++latest.current;
    billApi.deleted(page - 1, perPage, search)
      .then((res) => {
        if (mine !== latest.current) return;
        setList({ key, q: search, rows: res.data.content, total: res.data.totalElements });
        // A page that failed before (left and come back to) has now loaded.
        setFailedKey(null);
      })
      .catch(() => { if (mine === latest.current) setFailedKey(key); });
  }, [key, search, page, perPage]);

  const ready = list !== null && list.key === key;
  const failed = failedKey === key;
  const total = list?.total ?? 0;
  const totalPages = Math.max(1, Math.ceil(total / perPage));
  const toPage = (n: number) => {
    setPage(n);
    scrollRef.current?.scrollTo(0, 0);
  };

  return (
    <SidePanel title="Deleted Bills" onClose={onClose}>
      {/* The list stays (hidden) while a bill is open, so Back returns to the same place in it. */}
      <div className={openId !== null ? 'hidden' : 'flex flex-col flex-1 min-h-0'}>
        <div className="px-5 pt-4">
          <div className="relative">
            <Search size={16} className="absolute left-3.5 top-1/2 -translate-y-1/2 text-outline" />
            <input
              type="text"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Search by bill # or customer"
              aria-label="Search deleted bills"
              className="w-full pl-10 pr-4 py-2.5 bg-white rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20 shadow-[0_1px_16px_rgba(25,28,30,0.04)]"
            />
          </div>
        </div>
        <div ref={scrollRef} className="flex-1 overflow-y-auto px-5 py-4 space-y-3">
          {failed ? (
            <div className="py-16 text-center">
              <div className="flex justify-center text-outline/30 mb-2"><Trash2 size={28} /></div>
              <div className="text-sm text-outline">
                Couldn't load the deleted bills.{' '}
                <button type="button" onClick={() => setTries((n) => n + 1)} className="font-semibold text-primary hover:underline">
                  Try again
                </button>
              </div>
            </div>
          ) : !ready || list === null ? (
            <RowsSkeleton count={3} />
          ) : list.rows.length === 0 ? (
            <EmptyNote icon={<Trash2 size={28} />} text={list.q.trim() ? 'No deleted bills match.' : 'No deleted bills.'} />
          ) : (
            list.rows.map((row) => <Row key={row.id} row={row} onOpen={() => setOpenId(row.id)} />)
          )}
          {/* The tables' pager, under the rows (kept while the next page loads). */}
          {total > 0 && (
            <div className={`${cardClass} overflow-hidden`}>
              <TablePager page={Math.min(page, totalPages)} totalPages={totalPages} perPage={perPage}
                onPage={toPage} onPerPage={(n) => { setPerPage(n); toPage(1); }} />
            </div>
          )}
        </div>
      </div>
      {openId !== null && <DeletedBillView key={openId} id={openId} onBack={() => setOpenId(null)} />}
    </SidePanel>
  );
}

function DeletedChip() {
  return (
    <span className="text-[10px] font-bold uppercase tracking-wider px-2 py-0.5 rounded-md bg-red-50 text-red-600">Deleted</span>
  );
}

/** One deleted bill: number and customer, total and the Deleted chip, who deleted it and when, who made it. */
function Row({ row, onOpen }: { row: DeletedBillRow; onOpen: () => void }) {
  return (
    <button
      type="button"
      data-testid="deleted-bill-row"
      onClick={onOpen}
      className="w-full text-left bg-white rounded-2xl px-5 py-4 shadow-[0_1px_16px_rgba(25,28,30,0.04)] hover:bg-surface-container-low/50 transition-colors"
    >
      <div className="flex items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="text-sm font-semibold text-primary truncate">#{row.billNumber ?? ''}</div>
          <div className="text-sm font-semibold text-on-surface mt-0.5 truncate">{row.customerName ?? 'Walk-in'}</div>
        </div>
        <div className="flex flex-col items-end gap-1.5 shrink-0">
          <span className="text-sm font-extrabold text-on-surface">{money(row.totalAmount)}</span>
          <DeletedChip />
        </div>
      </div>
      <div className="mt-2 text-xs text-red-600">
        Deleted by {row.deletedByName ?? 'someone'} · {dayTime(row.deletedAt)}
      </div>
      {(row.createdByName || row.createdAt) && (
        <div className="mt-0.5 text-xs text-outline">
          Made{row.createdByName ? ` by ${row.createdByName}` : ''}{row.createdAt ? ` · ${day(row.createdAt)}` : ''}
        </div>
      )}
    </button>
  );
}

function RowsSkeleton({ count }: { count: number }) {
  return (
    <>
      {Array.from({ length: count }).map((_, i) => (
        <div key={i} className="bg-white rounded-2xl px-5 py-4 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="flex items-start justify-between">
            <div>
              <div className="sk h-4 w-28" />
              <div className="sk h-4 w-36 mt-1.5" />
            </div>
            <div className="sk h-4 w-20" />
          </div>
          <div className="sk h-3 w-48 mt-3" />
        </div>
      ))}
    </>
  );
}

/** One deleted bill, opened: read when it opens. */
function DeletedBillView({ id, onBack }: { id: number; onBack: () => void }) {
  // Undefined while it loads; null if it couldn't be read.
  const [found, setFound] = useState<DeletedBill | null | undefined>(undefined);

  useEffect(() => {
    let live = true;
    billApi.deletedBill(id)
      .then((res) => { if (live) setFound(res.data); })
      .catch(() => { if (live) setFound(null); });
    return () => { live = false; };
  }, [id]);

  return (
    <div className="flex-1 overflow-y-auto px-5 py-4">
      <button
        type="button"
        onClick={onBack}
        className="flex items-center gap-2 text-outline hover:text-on-surface mb-3 text-sm font-medium transition-colors"
      >
        <ArrowLeft size={16} /> Deleted Bills
      </button>
      {found === undefined ? (
        <div className="bg-white rounded-2xl p-5 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="sk h-6 w-40" />
          <div className="sk h-4 w-52 mt-2" />
          <div className="sk h-4 w-44 mt-2" />
          {[0, 1, 2].map((i) => <div key={i} className="sk h-4 w-full mt-4" />)}
        </div>
      ) : found === null ? (
        <EmptyNote icon={<Trash2 size={28} />} text="Couldn't load this bill. Go back and try again." />
      ) : (
        <BillCard deleted={found} />
      )}
    </div>
  );
}

/** A label on the left and its amount on the right. */
function Line({ label, children, className = 'text-on-surface' }: { label: string; children: ReactNode; className?: string }) {
  return (
    <div className={`flex justify-between gap-3 text-sm ${className}`}>
      <span className={className === 'text-on-surface' ? 'text-outline' : ''}>{label}</span>
      <span>{children}</span>
    </div>
  );
}

const quantity = (item: DeletedBillCopy['items'][number]) =>
  `${formatQty(item.quantity)}${item.unit ? ` ${item.unit}` : ''}`;

/** The bill as it was, like an open bill, with no actions. */
function BillCard({ deleted }: { deleted: DeletedBill }) {
  const b = deleted.bill;
  const discount = Number(b.discountAmount ?? 0);
  const tax = Number(b.taxAmount ?? 0);
  const roundOff = Number(b.roundOff ?? 0);
  const charges = b.charges ?? [];
  const returned = Number(b.returnedAmount ?? 0);
  const refunded = Number(b.refundedAmount ?? 0);
  const due = Number(b.dueAmount ?? 0);
  return (
    <div data-testid="deleted-bill" className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
      {/* Who made, edited and deleted it */}
      <div className="px-5 py-5 border-b border-outline-variant/40">
        <div className="flex items-start justify-between gap-3">
          <h4 className="text-lg font-extrabold text-on-surface break-all">{b.billNumber ?? 'Bill'}</h4>
          <span className="shrink-0 px-3 py-1 rounded-lg text-[10px] font-bold uppercase tracking-wider bg-red-50 text-red-600">
            Deleted
          </span>
        </div>
        {(b.createdByName || b.createdAt) && (
          <p className="text-sm text-outline mt-1">
            {b.createdByName ? <>Made by <span className="text-on-surface-variant">{b.createdByName}</span></> : 'Made'}
            {b.createdAt ? ` · ${dayTime(b.createdAt)}` : ''}
          </p>
        )}
        {b.editedByName && (
          <p className="text-xs text-amber-700 mt-0.5">
            Edited by {b.editedByName}{b.editedAt ? ` · ${dayTime(b.editedAt)}` : ''}
          </p>
        )}
        {b.status === 'CANCELLED' && (
          <p className="text-xs text-red-600 mt-0.5">
            Cancelled{b.cancelledByName ? ` by ${b.cancelledByName}` : ''}{b.cancelledAt ? ` · ${dayTime(b.cancelledAt)}` : ''}
          </p>
        )}
        <p className="text-sm font-semibold text-red-600 mt-2">
          Deleted by {deleted.deletedByName ?? 'someone'} · {dayTime(deleted.deletedAt)}
        </p>
        {deleted.reason && <p className="text-sm text-on-surface-variant mt-0.5">Reason: {deleted.reason}</p>}
        <p className="text-sm text-on-surface-variant mt-2">
          Customer: <span className="font-semibold">{b.customerName ?? 'Walk-in Customer'}</span>
          {b.customerPhone ? ` · ${b.customerPhone}` : ''}
        </p>
        {b.warehouseName && (
          <p className="text-sm text-on-surface-variant mt-0.5">Dispatched from: <span className="font-semibold">{b.warehouseName}</span></p>
        )}
        {!deleted.fullCopy && (
          <p className="mt-3 text-xs text-amber-700 bg-amber-50 rounded-lg px-3 py-2">
            Deleted before 29 Oct 2026, when less was kept. Only what was kept is shown.
          </p>
        )}
      </div>

      {/* Items */}
      <div className="px-5 py-5 border-b border-outline-variant/40">
        <div className="flex items-center justify-between mb-4">
          <span className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Items</span>
          <span className="text-[11px] font-semibold text-outline uppercase tracking-[0.05em]">Amount</span>
        </div>
        {b.items.length === 0 ? (
          <div className="text-sm text-outline">No items were kept for this bill.</div>
        ) : (
          <div className="space-y-4">
            {b.items.map((item, i) => (
              <div key={i} data-testid="deleted-bill-item" className="flex items-start justify-between gap-4">
                <div className="min-w-0">
                  <div className="text-sm font-semibold text-on-surface break-words">{item.productName}</div>
                  <div className="text-xs text-outline mt-1">
                    {quantity(item)} × {money(item.unitPrice)}
                    {(item.returnedQuantity ?? 0) > 0 && (
                      <span className="text-amber-700"> · {formatQty(item.returnedQuantity)} returned</span>
                    )}
                  </div>
                </div>
                <span className="text-sm font-bold text-on-surface shrink-0">
                  {item.totalPrice != null ? money(item.totalPrice) : ''}
                </span>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* Totals */}
      <div className="px-5 py-5 space-y-2 border-b border-outline-variant/40">
        {b.subtotal != null && <Line label="Subtotal">{money(b.subtotal)}</Line>}
        {discount > 0 && <Line label="Discount" className="text-red-500">-{money(discount)}</Line>}
        {tax > 0 && <Line label="Tax">{money(tax)}</Line>}
        {charges.map((c, i) => <Line key={`charge-${i}`} label={c.note?.trim() || 'Extra charge'}>+{money(c.amount)}</Line>)}
        {roundOff !== 0 && <Line label="Round off">{roundOff > 0 ? '+' : '-'}{money(Math.abs(roundOff))}</Line>}
        <div className="flex justify-between items-baseline text-base font-extrabold pt-2">
          <span className="text-on-surface">Total</span>
          <span className="text-primary">{money(b.totalAmount)}</span>
        </div>
        {returned > 0 && (
          <>
            <Line label="Returned" className="text-amber-700">-{money(returned)}</Line>
            <Line label="Net total" className="text-on-surface font-semibold">{money(Number(b.totalAmount ?? 0) - returned)}</Line>
          </>
        )}
        <Line label="Paid" className="text-green-600 font-semibold">{money(b.paidAmount)}</Line>
        {refunded > 0 && <Line label="Refunded" className="text-on-surface-variant">-{money(refunded)}</Line>}
        {due > 0 && <Line label="Due" className="text-amber-600 font-bold">{money(due)}</Line>}
      </div>

      {/* Returns */}
      {b.returns.length > 0 && (
        <div className="px-5 pt-5">
          <h3 className="text-sm font-bold text-on-surface mb-3">Returns</h3>
          <div className="space-y-2">
            {b.returns.map((r, i) => (
              <div key={r.returnNumber ?? i} className="p-3 bg-surface-container-low rounded-xl">
                <div className="flex items-center justify-between gap-3">
                  <div className="flex items-center gap-2 min-w-0">
                    <Undo2 size={14} className="text-amber-700 shrink-0" />
                    <span className="text-sm font-semibold text-on-surface truncate">{r.returnNumber}</span>
                  </div>
                  {r.createdAt && <span className="text-xs text-outline shrink-0">{dayTime(r.createdAt)}</span>}
                </div>
                <div className="mt-1.5 text-xs text-on-surface-variant">
                  {r.items.map((it) => `${it.productName} ×${formatQty(it.quantity)}`).join(', ')}
                </div>
                <div className="mt-1.5 flex flex-wrap gap-x-4 gap-y-0.5 text-xs">
                  <span className="text-on-surface">Value {money(r.totalAmount)}</span>
                  {Number(r.dueAdjusted ?? 0) > 0 && <span className="text-amber-700">Due reduced {money(r.dueAdjusted)}</span>}
                  {Number(r.refundAmount ?? 0) > 0 && (
                    <span className="text-green-700">
                      Refunded {money(r.refundAmount)}{r.refundMode ? ` via ${MODES[r.refundMode] ?? r.refundMode}` : ''}
                    </span>
                  )}
                  {r.restocked === false && <span className="text-red-600">Written off</span>}
                </div>
                {(r.reason || r.createdByName) && (
                  <div className="mt-1 text-[11px] text-outline">
                    {r.reason ? `“${r.reason}”` : ''}
                    {r.reason && r.createdByName ? ' · ' : ''}
                    {r.createdByName ? `by ${r.createdByName}` : ''}
                  </div>
                )}
              </div>
            ))}
          </div>
        </div>
      )}

      {/* Payments */}
      {b.payments.length > 0 && (
        <div className="px-5 pt-5">
          <h3 className="text-sm font-bold text-on-surface mb-3">Payment History</h3>
          <div className="space-y-2">
            {b.payments.map((p, i) => (
              <div key={i} data-testid="deleted-bill-payment" className="flex items-start gap-2 p-3 bg-surface-container-low rounded-xl">
                <CheckCircle size={14} className="text-green-500 shrink-0 mt-0.5" />
                {/* The amount and when on one line, who took it on its own (a long name wraps, never cut). */}
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-baseline justify-between gap-x-3">
                    <span className="text-sm text-on-surface">
                      {money(p.amount)}{p.paymentMode ? ` via ${MODES[p.paymentMode] ?? p.paymentMode}` : ''}
                    </span>
                    {p.paidAt && <span className="text-xs text-outline">{dayTime(p.paidAt)}</span>}
                  </div>
                  {p.receivedByName && <div className="text-[11px] text-outline break-words">Received by {p.receivedByName}</div>}
                </div>
              </div>
            ))}
          </div>
        </div>
      )}

      {b.notes && (
        <div className="px-5 pt-5">
          <h3 className="text-sm font-bold text-on-surface mb-1">Notes</h3>
          <p className="text-sm text-on-surface-variant break-words">{b.notes}</p>
        </div>
      )}

      {/* Everything done to it, ending with the delete */}
      {deleted.history.length > 0 && (
        <div className="px-5 py-5">
          <h3 className="text-sm font-bold text-on-surface mb-3">History</h3>
          <div className="p-4 bg-surface-container-low rounded-xl">
            <BillHistory history={deleted.history} />
          </div>
        </div>
      )}
      {deleted.history.length === 0 && <div className="pb-5" />}
    </div>
  );
}
