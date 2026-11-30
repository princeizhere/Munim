import { useEffect, useState } from 'react';
import { Printer, Share2, X } from 'lucide-react';
import PrintFormatToggle, { usePrintFormat } from './PrintFormatToggle';
import { printBill } from '../lib/printBill';
import { whatsappApi } from '../services/whatsappApi';
import type { Bill } from '../types';
import { offersLinkToo, sendBillLink, shareBillOnWhatsApp } from '../lib/shareBill';
import { usePrefetchedBillPdf } from '../hooks/usePrefetchedBillPdf';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { errorMessage } from './OrderShared';

/**
 * Outlined-peach button — same look as the site's other modal buttons (e.g. Record Payment).
 * Three share one row here (Cancel · WhatsApp · Print), so they split it evenly with less side padding.
 */
const rowButtonLook: React.CSSProperties = {
  backgroundColor: '#ffffff',
  border: '1.5px solid #e9bfa8',
  color: '#56523f',
  borderRadius: 12,
  padding: '12px 8px',
  minWidth: 0,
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

/**
 * "Print this bill?" popup — used after saving a bill (title "Bill saved") and
 * behind every Print button (a bill's panel on the Bills page). Same shell as the
 * site's compact modals (e.g. Record Payment): max-w-sm card, title + close,
 * outlined Cancel / action buttons. The paper size is chosen here and remembered: 80 mm (the
 * counter receipt) unless A4 (the bill's PDF) was picked on this device. On a computer whose
 * WhatsApp button shares the PDF, "Send a link instead" is under the buttons, for WhatsApp Web.
 */
export default function PrintBillDialog({
  bill,
  title = 'Print bill',
  share = false,
  onClose,
}: {
  bill: Bill;
  title?: string;
  /** Also offer "Send on WhatsApp" (after a bill is saved). */
  share?: boolean;
  onClose: () => void;
}) {
  const [format, setFormat] = usePrintFormat();
  const { showToast } = useToast();
  // Ready before the tap in Apple's browser engine, where the PDF goes to the share sheet (others fetch it on the tap).
  const pdf = usePrefetchedBillPdf(share ? bill : null);
  const [sharing, setSharing] = useState(false);
  const [printing, setPrinting] = useState(false);
  // A computer whose WhatsApp button shares the PDF: a link is offered too.
  const [linkToo] = useState(() => share && offersLinkToo());
  // WhatsApp from the firm's own number is set up on Munim's server: only then is any of it read here.
  const whatsappOn = !!useAuth().user?.features?.whatsapp;
  // Just saved, with the firm's number sending it by itself: say so, so it isn't shared twice.
  const [autoSending, setAutoSending] = useState(false);
  useEffect(() => {
    if (!share || !whatsappOn) return;
    let live = true;
    whatsappApi.bill(bill.id)
      .then((r) => { if (live) setAutoSending(r.data.state === 'CONNECTED' && r.data.autoSend && r.data.canSend); })
      .catch(() => { /* the share and print buttons work anyway */ });
    return () => { live = false; };
  }, [share, whatsappOn, bill.id]);
  const onShare = async () => {
    setSharing(true);
    try {
      const outcome = await shareBillOnWhatsApp(bill, pdf);
      // The PDF came too late for this tap's share sheet: the box stays open for the next tap.
      if (outcome === 'tapAgain') {
        showToast('The bill is ready. Tap WhatsApp again to share it.', 'info');
        return;
      }
      // The share sheet closed (WhatsApp may not be in it): the box stays open for the link.
      if (outcome === 'cancelled' && linkToo) return;
      if (outcome === 'shared') showToast('Bill shared', 'success');
      onClose();
    } catch (err) {
      showToast(errorMessage(err, "Couldn't share the bill"), 'error');
    } finally {
      setSharing(false);
    }
  };
  const onLink = async () => {
    try {
      await sendBillLink(bill);
      onClose();
    } catch (err) {
      showToast(errorMessage(err, "Couldn't share the bill"), 'error');
    }
  };
  // A4 waits for the bill's PDF: the box stays open until it's on its way to the printer.
  const onPrint = async () => {
    setPrinting(true);
    try {
      await printBill(bill, format);
      onClose();
    } catch (err) {
      showToast(errorMessage(err, "Couldn't print the bill"), 'error');
    } finally {
      setPrinting(false);
    }
  };

  useEffect(() => {
    const prev = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => { document.body.style.overflow = prev; window.removeEventListener('keydown', onKey); };
  }, [onClose]);

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={title}
      onMouseDown={onClose}
      className="overflow-y-auto"
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 50,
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
        className="bg-white w-full max-w-sm my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
        style={{
          borderRadius: 'var(--r-xl)',
          boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)',
          padding: 20,
        }}
      >
        <div className="flex items-center justify-between mb-5">
          <h3 className="text-lg font-bold text-on-surface m-0">{title}</h3>
          <button onClick={onClose} className="text-outline hover:text-on-surface" aria-label="Close">
            <X size={20} />
          </button>
        </div>
        <p className="text-sm text-on-surface-variant mb-4">
          {share ? (
            bill.customerId ? (
              <>Send the bill to <span className="font-semibold text-on-surface">{bill.customerName}</span> on WhatsApp, or print it.</>
            ) : (
              'Send the bill on WhatsApp, or print it.'
            )
          ) : bill.customerId ? (
            <>Do you want to print the bill for <span className="font-semibold text-on-surface">{bill.customerName}</span>?</>
          ) : (
            'Do you want to print this bill?'
          )}
        </p>
        <div className="space-y-4">
          {/* Total, Paid and Due side by side, a soft box each (two when nothing is due). */}
          <div className={`grid ${bill.dueAmount > 0 ? 'grid-cols-3' : 'grid-cols-2'} gap-2`}>
            <AmountBox label="Total" value={bill.totalAmount} className="bg-surface-container-low text-on-surface" />
            <AmountBox label="Paid" value={bill.paidAmount} className="bg-green-50 text-green-700" />
            {bill.dueAmount > 0 && <AmountBox label="Due" value={bill.dueAmount} className="bg-amber-50 text-amber-700" />}
          </div>
          <div className="flex items-center justify-end gap-3">
            <label className="text-xs font-semibold text-outline uppercase tracking-wider">Paper</label>
            <PrintFormatToggle value={format} onChange={setFormat} />
          </div>
          {share && autoSending && (
            <p className="text-[13px] text-green-800 bg-green-50 rounded-xl px-3 py-2.5">
              Going to {bill.customerName ?? 'the customer'} on WhatsApp from your number, by itself. The button below shares it from this device instead.
            </p>
          )}
          {/* Cancel · WhatsApp · Print: one row, three equal outlined buttons. */}
          <div className="flex gap-3 pt-2">
            <button type="button" onClick={onClose} style={{ ...rowButtonLook, borderColor: '#c9c4b1' }}>
              Cancel
            </button>
            {share && (
              <button type="button" onClick={onShare} disabled={sharing}
                aria-label="Send on WhatsApp"
                style={sharing ? { ...rowButtonLook, opacity: 0.5, cursor: 'not-allowed' } : rowButtonLook}>
                <Share2 size={14} />
                {sharing ? 'Opening…' : 'WhatsApp'}
              </button>
            )}
            <button type="button" onClick={onPrint} disabled={printing} autoFocus
              style={printing ? { ...rowButtonLook, opacity: 0.5, cursor: 'not-allowed' } : rowButtonLook}>
              <Printer size={14} />
              {printing ? 'Printing…' : 'Print'}
            </button>
          </div>
          {linkToo && (
            <button type="button" onClick={onLink} className="block mx-auto text-[13px] font-semibold text-[#1f9d55] hover:underline">
              Using WhatsApp Web? Send a link instead
            </button>
          )}
        </div>
      </div>
    </div>
  );
}

/** One amount in the saved bill's row: a small label over the amount; a long amount drops a size so it never wraps. */
function AmountBox({ label, value, className }: { label: string; value: number; className: string }) {
  const amount = Number(value ?? 0).toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  return (
    <div className={`rounded-xl px-3 py-2.5 min-w-0 ${className}`}>
      <div className="text-[10.5px] font-semibold text-outline uppercase tracking-[0.05em]">{label}</div>
      <div className={`mt-0.5 font-bold tabular-nums whitespace-nowrap ${amount.length > 7 ? 'text-[13px]' : 'text-base'}`}>
        <span className="text-[11px] font-semibold opacity-70">Rs. </span>{amount}
      </div>
    </div>
  );
}
