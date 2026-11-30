import type { Bill } from '../types';
import { mrpTag, paidLabel } from '../lib/bills';
import { formatPhone } from '../lib/phone';
import { cleanUnit, formatQty, formatQtyUnit } from '../lib/quantity';

/**
 * The bill as an 80 mm counter receipt (design 4, 1 Nov 2026): what Print prints (lib/printBill.ts);
 * the bill's panel shows the phone card instead (BillCard). Black only, since thermal heads
 * turn greys into dots; money in "Rs." (many printer fonts lack the rupee sign); each item on one
 * line as name · quantity with its unit · sale price (owner, 19 and 22 Nov 2026), a long name wrapping in its own column; the total in a black bar and, while anything is owed on this bill, its balance due in a box
 * (only this bill's: never the customer's other dues). No QR code (the owner, 1 Nov 2026).
 * Every size is in receipt pixels (`--u`, a 302nd of the paper's width: 80 mm is 302 CSS px), so
 * it scales to whatever width holds it, wrapping just as it prints.
 */

const SANS = "'Noto Sans', 'Segoe UI', Roboto, 'Helvetica Neue', Arial, sans-serif";

const CSS = `
.rcpt-paper { container-type: inline-size; background: #fff; color: #000; }
.rcpt {
  --u: calc(100cqw / 302);
  box-sizing: border-box;
  padding: calc(14 * var(--u)) calc(15 * var(--u)) calc(22 * var(--u));
  font-family: ui-monospace, 'SF Mono', Menlo, Consolas, 'Liberation Mono', 'Courier New', monospace;
  font-size: calc(11 * var(--u)); line-height: 1.4; font-variant-numeric: tabular-nums;
  text-align: left; overflow-wrap: anywhere;
}
.rcpt * { box-sizing: border-box; }
.rcpt .c { text-align: center; }
.rcpt .b { font-weight: 700; }
.rcpt-logo { display: block; max-width: calc(130 * var(--u)); max-height: calc(48 * var(--u)); margin: 0 auto calc(5 * var(--u)); object-fit: contain; filter: grayscale(1); }
.rcpt-shop { font-family: ${SANS}; font-weight: 700; font-size: calc(19 * var(--u)); letter-spacing: .06em; line-height: 1.15; text-transform: uppercase; }
.rcpt-rule { border-top: calc(1 * var(--u)) dashed #000; margin: calc(7 * var(--u)) 0; }
.rcpt-rule.dbl { border-top: calc(3 * var(--u)) double #000; }
.rcpt-row { display: flex; justify-content: space-between; gap: calc(8 * var(--u)); }
.rcpt-row > :first-child { min-width: 0; }
.rcpt-row > :last-child { text-align: right; white-space: nowrap; }
.rcpt-title { display: flex; justify-content: space-between; align-items: baseline; gap: calc(8 * var(--u)); }
.rcpt-title .t { font-family: ${SANS}; font-weight: 700; font-size: calc(13 * var(--u)); letter-spacing: .3em; }
.rcpt-title .no { font-weight: 700; font-size: calc(12.5 * var(--u)); text-align: right; }
.rcpt-void { border: calc(2 * var(--u)) solid #000; margin: calc(6 * var(--u)) 0; padding: calc(3 * var(--u)); text-align: center; font-weight: 700; font-size: calc(13 * var(--u)); letter-spacing: .12em; }
.rcpt-ind { padding-left: calc(10 * var(--u)); }
.rcpt-head { display: flex; justify-content: space-between; gap: calc(8 * var(--u)); font-weight: 700; font-size: calc(10 * var(--u)); letter-spacing: .06em; }
.rcpt-item { margin: calc(4 * var(--u)) 0; break-inside: avoid; }
.rcpt-line { display: grid; grid-template-columns: minmax(0, 1fr) minmax(calc(24 * var(--u)), max-content) minmax(calc(34 * var(--u)), max-content) minmax(calc(62 * var(--u)), max-content); column-gap: calc(6 * var(--u)); align-items: start; }
.rcpt-line > :nth-child(n + 2) { text-align: right; white-space: nowrap; }
/* The quantity in two columns (owner, 22 Nov 2026): its number right-aligned, so the numbers stand one under
   the other, and its unit after it, so every unit starts at one place ("1 PKT", "12 PC"). The unit and the
   rate keep fixed widths from the right; only a rare longer one widens its own line. */
.rcpt-line > .rcpt-unit { text-align: left; }
/* The rate likewise starts at one place on every line, its end wherever its digits run to (owner, 22 Nov 2026). */
.rcpt-line > .rcpt-rate { text-align: left; }
.rcpt-line > .rcpt-qtyh { grid-column: span 2; text-align: center; }
.rcpt-units { display: flex; flex-wrap: wrap; column-gap: calc(12 * var(--u)); }
.rcpt-units > * { white-space: nowrap; }
.rcpt-units b { flex-basis: 100%; }
.rcpt-inv { background: #000; color: #fff; margin: calc(6 * var(--u)) calc(-4 * var(--u)); padding: calc(5 * var(--u)) calc(8 * var(--u)); font-weight: 700; font-size: calc(14 * var(--u)); -webkit-print-color-adjust: exact; print-color-adjust: exact; }
.rcpt-box { border: calc(2 * var(--u)) solid #000; margin: calc(6 * var(--u)) calc(-4 * var(--u)) 0; padding: calc(5 * var(--u)) calc(8 * var(--u)) calc(6 * var(--u)); font-weight: 700; font-size: calc(14 * var(--u)); letter-spacing: .02em; break-inside: avoid; }
.rcpt-inv span, .rcpt-box span { font-family: ${SANS}; }
.rcpt-small { font-size: calc(10 * var(--u)); }
.rcpt-terms { white-space: pre-line; }
.rcpt-cut { margin-top: calc(12 * var(--u)); text-align: center; font-size: calc(10 * var(--u)); letter-spacing: .3em; }
`;

const num = (n: number | null | undefined) =>
  Number(n ?? 0).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const rs = (n: number) => `Rs. ${num(n)}`;
const when = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' });

/** A label on the left and its value on the right; bold for the figures that matter. */
function Row({ k, v, b = false }: { k: string; v: string; b?: boolean }) {
  return (
    <div className={b ? 'rcpt-row b' : 'rcpt-row'}>
      <span>{k}</span>
      <span>{v}</span>
    </div>
  );
}

export default function BillReceipt({ bill, className = '' }: { bill: Bill; className?: string }) {
  const cancelled = bill.status === 'CANCELLED';
  const roundOff = Number(bill.roundOff ?? 0);
  const charges = bill.charges ?? [];
  const returned = Number(bill.returnedAmount ?? 0);
  const refunded = Number(bill.refundedAmount ?? 0);
  const due = Number(bill.dueAmount ?? 0);
  const contact = [bill.customerPhone && formatPhone(bill.customerPhone), bill.customerArea].filter(Boolean).join(' · ');
  const lines = bill.items.length;

  return (
    <div className={`rcpt-paper ${className}`}>
      <style>{CSS}</style>
      <div className="rcpt">
        {bill.shopLogoUrl && <img className="rcpt-logo" src={bill.shopLogoUrl} alt="" />}
        <div className="c">
          <div className="rcpt-shop">{bill.shopName || 'Bill'}</div>
          {bill.shopAddress && <div>{bill.shopAddress}</div>}
          {bill.shopPhone && <div>Ph: {bill.shopPhone}</div>}
        </div>

        <div className="rcpt-rule dbl" />
        <div className="rcpt-title"><span className="t">BILL</span><span className="no">{bill.billNumber}</span></div>
        {cancelled && <div className="rcpt-void">*** CANCELLED ***</div>}
        <Row k="Date" v={when(bill.createdAt)} />
        {bill.createdByName && <Row k="Billed by" v={bill.createdByName} />}
        {bill.editedAt && <Row k="Edited" v={when(bill.editedAt)} />}
        {cancelled && bill.cancelledAt && <Row k="Cancelled" v={when(bill.cancelledAt)} />}
        <div className="rcpt-rule" />
        <div className="b">To: {bill.customerId ? bill.customerName : 'Walk-in Customer'}</div>
        {contact && <div className="rcpt-ind">{contact}</div>}

        <div className="rcpt-rule" />
        <div className="rcpt-head rcpt-line"><span>ITEM</span><span className="rcpt-qtyh">QTY</span><span className="rcpt-rate">RATE</span></div>
        <div className="rcpt-rule" />
        {bill.items.map((it, i) => (
          <div key={it.id ?? i} className="rcpt-item">
            <div className="rcpt-line">
              <span>{it.productName}{it.mrp && it.mrp > 0 ? ` ${mrpTag(it.mrp)}` : ''}</span>
              {/* With its unit on every line, PC too, a line without one as PC (owner, 22 Nov 2026): "1" alone read
                  as one piece for a carton at Rs 1,700. */}
              <span className="rcpt-qty">{formatQty(it.quantity)}</span>
              <span className="rcpt-unit">{cleanUnit(it.unit)}</span>
              <span className="rcpt-rate">{num(it.unitPrice)}</span>
            </div>
            {(it.returnedQuantity ?? 0) > 0 && <div className="rcpt-ind">{formatQtyUnit(it.returnedQuantity, cleanUnit(it.unit))} returned</div>}
          </div>
        ))}
        <div className="rcpt-rule" />
        <div className="rcpt-units">
          <b>{lines} item{lines === 1 ? '' : 's'}</b>
        </div>
        <div className="rcpt-rule" />

        {/* Subtotal only when a discount, tax, extra charge or round-off makes it differ from the total (owner, 1 Nov 2026). */}
        {(bill.discountAmount > 0 || Number(bill.taxAmount ?? 0) !== 0 || charges.length > 0 || roundOff !== 0) && <Row k="Subtotal" v={num(bill.subtotal)} />}
        {bill.discountAmount > 0 && <Row k="Discount" v={`-${num(bill.discountAmount)}`} />}
        {bill.taxAmount > 0 && <Row k="Tax" v={num(bill.taxAmount)} />}
        {charges.map((c, i) => <Row key={`charge-${i}`} k={c.note?.trim() || 'Extra charge'} v={`+${num(c.amount)}`} />)}
        {roundOff !== 0 && <Row k="Round off" v={`${roundOff > 0 ? '+' : '-'}${num(Math.abs(roundOff))}`} />}
        <div className="rcpt-row rcpt-inv"><span>TOTAL</span><span>{rs(bill.totalAmount)}</span></div>
        {returned > 0 && (
          <>
            <Row k="Returned" v={`-${num(returned)}`} />
            <Row k="Net total" v={num(Number(bill.totalAmount) - returned)} b />
          </>
        )}
        {bill.paidAmount > 0 && <Row k={paidLabel(bill)} v={num(bill.paidAmount)} />}
        {refunded > 0 && <Row k="Refunded" v={`-${num(refunded)}`} />}
        {due > 0 && !cancelled && <div className="rcpt-row rcpt-box"><span>BALANCE DUE</span><span>{rs(due)}</span></div>}

        <div className="rcpt-rule" />
        <div className="c b">Thank you! Visit again.</div>
        {bill.billTerms && <div className="c rcpt-small rcpt-terms">{bill.billTerms}</div>}
        <div className="rcpt-cut">- - - - - - - - - - - - - - -</div>
      </div>
    </div>
  );
}
