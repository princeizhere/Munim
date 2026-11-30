import type { ReactNode } from 'react';
import type { Bill } from '../types';
import { paidMode } from '../lib/bills';
import { formatPhone } from '../lib/phone';
import { initialsOf } from '../lib/format';
import { formatQtyUnit } from '../lib/quantity';

/**
 * The bill as its customer reads it on a phone (design 5, the "WhatsApp card"): what the bill's panel
 * shows since 1 Nov 2026 (the owner: the side panel shows "this kind of structure"; Print keeps the
 * 80 mm receipt, BillReceipt). From the top: a terracotta band with the firm, the bill's number and
 * time; a white card over it with the customer and the balance due on this bill (this bill − paid; never
 * the customer's other dues, which the Customers page shows: the owner, 1 Nov 2026); the items, each on
 * two lines, with the totals (Subtotal only with a discount or tax; no amount in words); then who billed
 * it, the firm's phone and its terms.
 * No pay QR code. A cancelled bill says so where the due would be; returns
 * show as Returned and Net total, and the boxes count this bill after them. The band runs edge to
 * edge: the panel takes its own padding back with `className` (negative margins), and the cards sit
 * in by the same 20 px.
 */

/** Munim's terracotta, with a faint ring at the top right (drawn, so nothing sticks out of the panel). */
const BAND = 'radial-gradient(circle at calc(100% - 50px) 40px, transparent 82px, rgb(255 255 255 / 0.07) 82px 110px, transparent 110px), #bd5733';
const label = 'text-[10.5px] font-bold uppercase tracking-[0.13em] text-outline';
const card = 'mx-5 rounded-[20px] bg-white shadow-[0_1px_0_rgba(28,25,23,0.04),0_10px_30px_-18px_rgba(28,25,23,0.35)]';

const digits = (n: number, paise: boolean) =>
  Math.abs(n).toLocaleString('en-IN', { minimumFractionDigits: paise ? 2 : 0, maximumFractionDigits: 2 });
const sign = (n: number) => (n < 0 ? '−' : '');
/** "₹47,188.35"; "−₹500.00" below zero. */
const rs = (n: number) => `${sign(n)}₹${digits(n, true)}`;
/** "₹2,150", with paise only when there are any ("₹142.50"): the rates and the small boxes. */
const rsShort = (n: number) => `${sign(n)}₹${digits(n, Math.round(n * 100) % 100 !== 0)}`;
/** "1 Nov 2026 · 11:47 am" */
const dayTime = (iso: string) => {
  const d = new Date(iso);
  return `${d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' })} · ${d.toLocaleTimeString('en-IN', { hour: 'numeric', minute: '2-digit' })}`;
};
const isToday = (iso: string) => new Date(iso).toDateString() === new Date().toDateString();

export default function BillCard({ bill, className = '' }: { bill: Bill; className?: string }) {
  const cancelled = bill.status === 'CANCELLED';
  const total = Number(bill.totalAmount ?? 0);
  const roundOff = Number(bill.roundOff ?? 0);
  const charges = bill.charges ?? [];
  const returned = Number(bill.returnedAmount ?? 0);
  const refunded = Number(bill.refundedAmount ?? 0);
  const paid = Number(bill.paidAmount ?? 0);
  const due = Number(bill.dueAmount ?? 0);
  // This bill after what came back; with paid less what was paid back, net − paid = the balance due.
  const net = total - returned;
  const settled = due <= 0;
  const payments = bill.payments ?? [];
  const mode = paidMode(bill);
  const paidToday = payments.length > 0 && payments.every((p) => isToday(p.paidAt));
  // The small boxes under the due: this bill, and paid.
  const steps: { k: string; v: string; green?: boolean }[] = [
    { k: 'This bill', v: rsShort(net) },
    { k: `− Paid${mode ? ` · ${mode}` : ''}`, v: rsShort(paid - refunded), green: true },
  ];
  // Their figures shrink to fit a box when long (lakhs with paise, on a phone) rather than break: about 0.57 em a character.
  const stepSize = `min(14px, calc((100cqw / ${steps.length} - 20px) / ${(0.57 * Math.max(...steps.map((s) => s.v.length))).toFixed(2)}))`;
  const customer = (bill.customerId && bill.customerName) || 'Walk-in Customer';
  const firm = bill.shopName || 'Bill';
  const lines = bill.items.length;

  return (
    <div className={className}>
      {/* The firm, the bill's number and when it was made */}
      <div className="text-white px-[22px] pt-[22px] pb-[62px]" style={{ background: BAND }}>
        <div className="flex items-center gap-3">
          <div className="w-[46px] h-[46px] shrink-0 rounded-[14px] bg-white flex items-center justify-center overflow-hidden">
            {bill.shopLogoUrl ? (
              <img src={bill.shopLogoUrl} alt="" className="w-full h-full object-contain p-1" />
            ) : (
              <span className="text-[15px] font-extrabold text-[#bd5733]">{initialsOf(firm)}</span>
            )}
          </div>
          <div className="min-w-0">
            <div className="text-xl font-bold leading-tight tracking-[-0.02em] break-words">{firm}</div>
            {bill.shopAddress && <div className="text-xs text-white/85 break-words">{bill.shopAddress}</div>}
          </div>
        </div>
        <div className="mt-4 flex flex-wrap items-baseline justify-between gap-x-3 gap-y-0.5 text-xs text-white/90">
          <h4 className="font-normal">Bill <b className="text-[13.5px] font-bold tracking-[0.01em] break-all">{bill.billNumber}</b></h4>
          <span className="tabular-nums">{dayTime(bill.createdAt)}</span>
        </div>
      </div>

      {/* Who it's for and what they owe */}
      <div className={`${card} @container relative -mt-11 px-[18px] sm:px-5 pt-[18px] pb-4`} data-testid="bill-due">
        <div className="pb-3 border-b border-dashed border-outline-variant/70">
          <div className="text-[15.5px] font-bold tracking-[-0.01em] text-on-surface break-words">{customer}</div>
          {(bill.customerArea || bill.customerPhone) && (
            <div className="text-xs text-outline break-words">
              {bill.customerArea}
              {bill.customerArea && bill.customerPhone && ' · '}
              {bill.customerPhone && <a href={`tel:${bill.customerPhone}`} className="hover:text-primary">{formatPhone(bill.customerPhone)}</a>}
            </div>
          )}
        </div>
        {cancelled ? (
          <div className="mt-3">
            <div className="flex items-center gap-2">
              <span className={label}>Bill total</span>
              <Chip className="bg-red-50 text-red-600">Cancelled</Chip>
            </div>
            <Amount value={total} className="text-outline line-through decoration-2" />
            <div className="mt-1 text-xs text-outline">Nothing is due on a cancelled bill.</div>
          </div>
        ) : (
          <>
            <div className="mt-3">
              <div className={label}>Balance due</div>
              <div className="flex flex-wrap items-center gap-x-3">
                <Amount value={due} className={settled ? 'text-on-surface' : 'text-[#bd5733]'} />
                {settled && <Chip className="bg-green-100 text-green-700">Paid</Chip>}
              </div>
            </div>
            <div
              className={`mt-3.5 grid grid-cols-2 rounded-xl bg-surface-container-low tabular-nums [&>div+div]:border-l [&>div+div]:border-surface-container-high`}
              style={{ fontSize: stepSize }}
            >
              {steps.map((s) => <Step key={s.k} k={s.k} green={s.green}>{s.v}</Step>)}
            </div>
          </>
        )}
      </div>

      {/* The items, each on two lines, then the totals */}
      <div className={`${card} mt-3 px-[18px] sm:px-5 pt-4 pb-3.5`} data-testid="bill-items">
        <div className="flex items-baseline justify-between gap-3 mb-1">
          <span className={`${label} shrink-0`}>{lines} item{lines === 1 ? '' : 's'}</span>
        </div>
        {lines === 0 && <div className="py-2.5 text-sm text-outline border-b border-surface-container">No items on this bill.</div>}
        {bill.items.map((it, i) => (
          <div key={it.id ?? i} className="flex justify-between gap-3 py-[9px] border-b border-surface-container">
            <div className="min-w-0">
              <div className="text-[13.5px] font-semibold text-on-surface break-words">{it.productName}</div>
              <div className="mt-px text-xs text-outline tabular-nums">
                <b className="font-semibold text-on-surface-variant">{formatQtyUnit(it.quantity, it.unit)}</b> × {rsShort(it.unitPrice)}
                {(it.returnedQuantity ?? 0) > 0 && <span className="text-amber-700"> · {formatQtyUnit(it.returnedQuantity, it.unit)} returned</span>}
              </div>
            </div>
            <div className="shrink-0 text-[13.5px] font-semibold text-on-surface tabular-nums whitespace-nowrap">{rs(it.totalPrice)}</div>
          </div>
        ))}

        <div className="pt-2.5 text-[13px] text-on-surface-variant tabular-nums" data-testid="bill-totals">
          {/* Subtotal only when a discount, tax, extra charge or round-off makes it differ from the total (owner, 1 Nov 2026). */}
          {(bill.discountAmount > 0 || Number(bill.taxAmount ?? 0) !== 0 || charges.length > 0 || roundOff !== 0) && <Row k="Subtotal">{rs(bill.subtotal)}</Row>}
          {bill.discountAmount > 0 && <Row k="Discount">− {rs(bill.discountAmount)}</Row>}
          {Number(bill.taxAmount ?? 0) !== 0 && <Row k="Tax">{rs(bill.taxAmount)}</Row>}
          {/* Each extra charge on its own line. */}
          {charges.map((c, i) => <Row key={`charge-${i}`} k={c.note?.trim() || 'Extra charge'}>+ {rs(c.amount)}</Row>)}
          {roundOff !== 0 && <Row k="Round off">{roundOff > 0 ? '+' : '−'} {rs(Math.abs(roundOff))}</Row>}
          <div className="mt-1.5 pt-2 border-t border-surface-container flex justify-between gap-3 text-base font-bold tracking-[-0.01em] text-on-surface">
            <span>Bill total</span>
            <span className="whitespace-nowrap">{rs(total)}</span>
          </div>
          {returned > 0 && (
            <>
              <Row k="Returned" className="text-amber-700">− {rs(returned)}</Row>
              <Row k="Net total" className="font-semibold text-on-surface">{rs(net)}</Row>
            </>
          )}
          {paid > 0 && (
            <Row k={`Paid${mode ? ` by ${mode}` : ''}${paidToday ? ' today' : ''}`} valueClass="font-semibold text-green-700">− {rs(paid)}</Row>
          )}
          {refunded > 0 && <Row k="Refunded">− {rs(refunded)}</Row>}
          {/* No "Left on this bill": the balance due at the top is just that. */}
        </div>
      </div>

      {/* Who billed it, the firm's phone and its terms */}
      <div className="mx-5 mt-4 text-center text-xs leading-relaxed text-outline break-words">
        {(bill.createdByName || bill.shopPhone) && (
          <div>
            {bill.createdByName && <>Billed by <b className="font-semibold text-on-surface-variant">{bill.createdByName}</b></>}
            {bill.createdByName && bill.shopPhone && ' · '}
            {bill.shopPhone && <>Questions? Call <b className="font-semibold text-on-surface-variant">{bill.shopPhone}</b></>}
          </div>
        )}
        {!cancelled && <div>Thank you for your business!</div>}
        {bill.billTerms && <div className="mt-1 text-[11.5px] whitespace-pre-line">{bill.billTerms}</div>}
      </div>
    </div>
  );
}

/** The big figure: a smaller rupee sign (a block of its own, so a strike-through passes it by), then the amount with its paise. */
function Amount({ value, className }: { value: number; className: string }) {
  return (
    <div className={`mt-0.5 text-[36px] sm:text-[42px] font-extrabold leading-[1.05] tracking-[-0.035em] tabular-nums break-all ${className}`}>
      {sign(value)}<span className="inline-block mr-0.5 text-[21px] sm:text-2xl font-bold align-[5px]">₹</span>{digits(value, true)}
    </div>
  );
}

/** One of the small boxes under the due: its label, then the amount. */
function Step({ k, green = false, children }: { k: string; green?: boolean; children: ReactNode }) {
  return (
    <div className="min-w-0 px-2.5 pt-2 pb-[9px]">
      <div className="text-[10.5px] font-semibold text-outline">{k}</div>
      <div className={`mt-px font-bold [overflow-wrap:anywhere] ${green ? 'text-green-700' : 'text-on-surface'}`}>{children}</div>
    </div>
  );
}

/** A line of the totals: the label on the left, the amount on the right. */
function Row({ k, className = '', valueClass = '', children }: { k: string; className?: string; valueClass?: string; children: ReactNode }) {
  return (
    <div className={`flex justify-between gap-3 py-0.5 ${className}`}>
      <span className="min-w-0">{k}</span>
      <span className={`shrink-0 whitespace-nowrap ${valueClass}`}>{children}</span>
    </div>
  );
}

function Chip({ className, children }: { className: string; children: ReactNode }) {
  return <span className={`inline-flex items-center rounded-md px-2 py-0.5 text-[11px] font-bold uppercase tracking-wider ${className}`}>{children}</span>;
}
