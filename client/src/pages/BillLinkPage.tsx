import { useEffect, useState } from 'react';
import { useParams } from 'react-router-dom';
import { FileDown } from 'lucide-react';
import { publicBillApi, type PublicBill } from '../services/billApi';
import { formatQtyUnit } from '../lib/quantity';

/**
 * `/b/<token>`: a bill its customer opens from WhatsApp, with no sign-in. Shows only that bill
 * (the firm, the items, the totals) and downloads its PDF. A link that stopped working (expired,
 * or the bill was deleted) says so.
 */

const rs = (n: number | null | undefined) =>
  `Rs. ${Number(n ?? 0).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

const when = (iso: string) =>
  new Date(iso).toLocaleString('en-IN', { day: 'numeric', month: 'short', year: 'numeric', hour: 'numeric', minute: '2-digit' });

export default function BillLinkPage() {
  const { token = '' } = useParams<{ token: string }>();
  const [bill, setBill] = useState<PublicBill | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    // Never indexed, and the token never leaves in a Referer.
    const metas = [['robots', 'noindex, nofollow'], ['referrer', 'no-referrer']].map(([name, content]) => {
      const m = document.createElement('meta');
      m.name = name;
      m.content = content;
      document.head.appendChild(m);
      return m;
    });
    return () => metas.forEach((m) => m.remove());
  }, []);

  useEffect(() => {
    let live = true;
    publicBillApi.get(token)
      .then((res) => {
        if (!live) return;
        setBill(res.data);
        document.title = `Bill ${res.data.billNumber} · ${res.data.firmName}`;
      })
      .catch(() => { if (live) setFailed(true); });
    return () => { live = false; };
  }, [token]);

  if (failed) {
    return (
      <Shell>
        <div className="bg-white rounded-2xl p-8 text-center shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <h1 className="text-lg font-bold text-on-surface">This bill link doesn't work any more</h1>
          <p className="text-sm text-outline mt-2">Ask the shop to send the bill again.</p>
        </div>
      </Shell>
    );
  }
  if (!bill) {
    return (
      <Shell>
        <div className="bg-white rounded-2xl p-8 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
          <div className="sk h-6 w-48" />
          <div className="sk h-4 w-64 mt-3" />
          <div className="sk h-40 w-full mt-6" />
        </div>
      </Shell>
    );
  }

  const cancelled = bill.status === 'CANCELLED';
  return (
    <Shell>
      <div className="bg-white rounded-2xl shadow-[0_1px_16px_rgba(25,28,30,0.04)] overflow-hidden">
        <div className="px-5 sm:px-7 py-6 flex flex-wrap items-start justify-between gap-4 border-b border-outline-variant/40">
          <div className="min-w-0">
            <h1 className="text-xl font-extrabold text-on-surface">{bill.firmName}</h1>
            {bill.firmAddress && <p className="text-sm text-outline mt-1 whitespace-pre-line">{bill.firmAddress}</p>}
            {bill.firmPhone && <p className="text-sm text-outline">Phone: {bill.firmPhone}</p>}
          </div>
          <div className="text-right">
            <div className="text-xs font-bold uppercase tracking-wider text-primary">Bill</div>
            <div className="text-base font-bold text-on-surface">{bill.billNumber}</div>
            {bill.createdAt && <div className="text-xs text-outline">{when(bill.createdAt)}</div>}
            {cancelled && <div className="mt-1 inline-block text-[10px] font-bold uppercase tracking-wider px-2 py-0.5 rounded-md bg-red-50 text-red-600">Cancelled</div>}
          </div>
        </div>

        {bill.customerName && (
          <div className="px-5 sm:px-7 pt-5 text-sm text-outline">
            Bill to <span className="font-semibold text-on-surface">{bill.customerName}</span>
          </div>
        )}

        <div className="px-5 sm:px-7 py-5">
          <div className="grid grid-cols-[minmax(0,1fr)_auto_auto] gap-x-4 text-[11px] font-semibold uppercase tracking-[0.05em] text-outline pb-2 border-b border-outline-variant/40">
            <span>Item</span><span className="text-right">Qty × Rate</span><span className="text-right">Amount</span>
          </div>
          {bill.items.map((item, i) => (
            <div key={i} className="grid grid-cols-[minmax(0,1fr)_auto_auto] gap-x-4 py-2.5 text-sm border-b border-outline-variant/30">
              <span className="text-on-surface break-words">
                {item.name}
                {item.returnedQuantity > 0 && <span className="text-xs text-amber-700"> · {formatQtyUnit(item.returnedQuantity, item.unit)} returned</span>}
              </span>
              {/* "2.5 kg" and "× Rs. 40.00" each stay whole; on a narrow phone the rate goes under. */}
              <span className="text-right text-on-surface-variant tabular-nums">
                <span className="whitespace-nowrap">{formatQtyUnit(item.quantity, item.unit)}</span>{' '}
                <span className="whitespace-nowrap">× {rs(item.unitPrice)}</span>
              </span>
              <span className="text-right font-semibold text-on-surface tabular-nums whitespace-nowrap">{rs(item.totalPrice)}</span>
            </div>
          ))}

          <div className="mt-4 ml-auto max-w-xs space-y-1.5 text-sm">
            <Row label="Subtotal" value={rs(bill.subtotal)} />
            {bill.discount > 0 && <Row label="Discount" value={`- ${rs(bill.discount)}`} />}
            {(bill.charges ?? []).map((c, i) => (
              <Row key={`charge-${i}`} label={c.note || 'Extra charge'} value={`+ ${rs(c.amount)}`} />
            ))}
            {(bill.roundOff ?? 0) !== 0 && (
              <Row label="Round off" value={`${(bill.roundOff ?? 0) > 0 ? '+' : '-'} ${rs(Math.abs(bill.roundOff ?? 0))}`} />
            )}
            <Row label="Total" value={rs(bill.total)} strong />
            {bill.returned > 0 && <Row label="Returned" value={`- ${rs(bill.returned)}`} />}
            <Row label="Paid" value={rs(bill.paid)} />
            {!cancelled && bill.due > 0 && <Row label="Due" value={rs(bill.due)} strong accent />}
          </div>
        </div>

        <div className="px-5 sm:px-7 pb-6">
          <a
            href={publicBillApi.pdfUrl(token)}
            download={bill.pdfFileName}
            rel="noreferrer"
            className="w-full sm:w-auto inline-flex items-center justify-center gap-2 px-5 py-3 rounded-xl text-sm font-semibold text-white bg-primary hover:opacity-90 transition-opacity"
          >
            <FileDown size={16} /> Download PDF
          </a>
        </div>
      </div>
      <p className="text-center text-xs text-outline mt-6">Sent with Munim</p>
    </Shell>
  );
}

function Shell({ children }: { children: React.ReactNode }) {
  return (
    <div className="min-h-screen bg-surface px-4 py-8 sm:py-12">
      <div className="max-w-2xl mx-auto">{children}</div>
    </div>
  );
}

function Row({ label, value, strong = false, accent = false }: { label: string; value: string; strong?: boolean; accent?: boolean }) {
  return (
    <div className={`flex justify-between gap-4 ${strong ? 'font-bold text-on-surface' : 'text-on-surface-variant'}`}>
      <span>{label}</span>
      <span className={`tabular-nums ${accent ? 'text-amber-700' : ''}`}>{value}</span>
    </div>
  );
}
