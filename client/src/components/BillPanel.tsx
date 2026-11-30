import { useEffect, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { useNavigate } from 'react-router-dom';
import { ArrowLeft, Ban, FileDown, Link2, MoreHorizontal, Pencil, Printer, Receipt, Send, Trash2, Undo2, X } from 'lucide-react';
import { billApi, DELETE_REASON_MAX, DELETE_REASON_MIN, type BillRow } from '../services/billApi';
import type { Bill } from '../types';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { PERMISSIONS } from '../lib/permissions';
import { downloadPdf, fetchBillPdf, offersLinkToo, sendBillLink, shareBillOnWhatsApp } from '../lib/shareBill';
import { usePrefetchedBillPdf } from '../hooks/usePrefetchedBillPdf';
import BillCard from './BillCard';
import ConfirmDialog from './ConfirmDialog';
import PrintBillDialog from './PrintBillDialog';
import ReturnItemsDialog, { hasReturnableItems } from './ReturnItemsDialog';
import { EmptyNote } from './CustomerPanel';
import { cardClass, errorMessage, formatRs, primaryBtn } from './OrderShared';

/**
 * One bill, in a side panel over the Bills page. It's the only place a bill opens: from its row,
 * or from a link anywhere else (`/bills?bill=<id>`, lib/bills.ts). Laid out like the other side
 * panels (Loading & Delivery's, the Subscription page's, Customers' Payment History): the bill
 * itself as its customer reads it on a phone (BillCard, 1 Nov 2026: the firm's band, the customer
 * and the total due, the items and totals; Print keeps its 80 mm receipt), then its status and who
 * made, edited and cancelled it, then a card each for the delivery and the returns (a payment is
 * recorded from the bill's row on the Bills page since 2 Nov 2026, in the Customers page's window). The panel shows the bill and its items only: no activity timeline and
 * no Payment History since 30 Oct 2026 (the owner: "only the bills and items"; both are in the
 * bill's history panel, BillHistoryPanel); who did what stays on the record itself. The footer is one row (30 Oct 2026):
 * Edit for those allowed, then Print, WhatsApp (the PDF through the share sheet where the browser
 * can, else a link) and PDF as icons, and ⋯ More with Send WhatsApp link (a computer whose WhatsApp
 * shares the PDF, for WhatsApp Web), Return items, Cancel bill and Delete bill (with a reason), each
 * for those allowed. The bill is read once, when the panel opens (from the Bills list its card shows the
 * row meanwhile); a payment, a return or cancelling answers with the whole bill, so it isn't read again.
 */

const money = (n: number | null | undefined) => formatRs(Number(n ?? 0));

/**
 * The footer's icon buttons (Print, WhatsApp, PDF, ⋯): square, as tall as Edit, in the outlined
 * look of `savePrintLook` (white, warm border), with a soft hover.
 */
const squareBtn =
  'w-10 h-10 shrink-0 inline-flex items-center justify-center rounded-xl bg-white border-[1.5px] border-[#e9bfa8] text-[#56523f] shadow-[0_1px_2px_rgba(41,38,27,0.04)] transition-colors enabled:hover:bg-surface-container-low';

export default function BillPanel({ billId, listed, from, onBack, onClose, onChanged, onDeleted }: {
  billId: number;
  /** The bill's row in the Bills list: its card shows that until the whole bill is read. */
  listed: BillRow | null;
  /** Opened from another page ("Customers"): a link back there, the browser's Back. */
  from: string | null;
  onBack: () => void;
  onClose: () => void;
  /** The bill after a payment, a return or cancelling, for the list. */
  onChanged: (bill: Bill) => void;
  /** It was deleted. */
  onDeleted: (bill: DeletableBill) => void;
}) {
  const { hasPermission } = useAuth();
  const { showToast } = useToast();
  const navigate = useNavigate();
  const canManage = hasPermission(PERMISSIONS.BILLS_MANAGE);
  // Editing reopens the bill in Billing, so it needs billing rights too.
  const canEdit = canManage && hasPermission(PERMISSIONS.BILLING_CREATE);
  // Deleting a bill is limited to the shop's Owner and Manager.
  const canDelete = hasPermission(PERMISSIONS.BILLS_DELETE);

  // The whole bill: undefined while it's read, null if it couldn't be.
  const [read, setRead] = useState<Bill | null | undefined>(undefined);
  const bill = read ?? null;
  // The bill's card: the list's row until the whole bill is read.
  const head: (BillRow & Partial<Bill>) | null = read ?? listed;
  // Ready before the WhatsApp tap in Apple's browser engine (its share sheet needs it at once).
  const pdf = usePrefetchedBillPdf(bill);
  const [sharing, setSharing] = useState(false);
  // A computer whose WhatsApp button shares the PDF: ⋯ More has the link too.
  const [linkToo] = useState(offersLinkToo);
  const [printOpen, setPrintOpen] = useState(false);
  const [returnOpen, setReturnOpen] = useState(false);
  const [confirmCancel, setConfirmCancel] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);

  useEffect(() => {
    // Without its history (the bill's history panel shows that); cancelled if the panel closes first.
    const ctrl = new AbortController();
    billApi.getById(billId, { history: false, signal: ctrl.signal })
      .then((res) => setRead(res.data))
      .catch(() => { if (!ctrl.signal.aborted) setRead(null); });
    return () => ctrl.abort();
  }, [billId]);

  /** After a change: the whole bill as the server sent it back (for the list too), so no second read. */
  const changed = (updated: Bill) => {
    onChanged(updated);
    setRead(updated);
  };

  const handleWhatsApp = async () => {
    if (!bill) return;
    setSharing(true);
    try {
      const outcome = await shareBillOnWhatsApp(bill, pdf);
      if (outcome === 'shared') showToast('Bill shared', 'success');
      else if (outcome === 'tapAgain') showToast('The bill is ready. Tap WhatsApp again to share it.', 'info');
      else if (outcome === 'cancelled' && linkToo) showToast('No WhatsApp in the list? Use ⋯ More → Send WhatsApp link.', 'info');
    } catch (err) {
      showToast(errorMessage(err, "Couldn't share the bill"), 'error');
    } finally {
      setSharing(false);
    }
  };

  const handleLink = async () => {
    if (!bill) return;
    try {
      await sendBillLink(bill);
    } catch (err) {
      showToast(errorMessage(err, "Couldn't share the bill"), 'error');
    }
  };

  const handlePdf = async () => {
    if (!bill) return;
    try {
      downloadPdf(pdf ?? await fetchBillPdf(bill));
    } catch (err) {
      showToast(errorMessage(err, "Couldn't download the PDF"), 'error');
    }
  };

  const handleCancel = async () => {
    if (!bill) return;
    setCancelling(true);
    try {
      const res = await billApi.cancel(bill.id);
      setConfirmCancel(false);
      showToast(`Bill ${bill.billNumber} cancelled`, 'success');
      changed(res.data);
    } catch (err) {
      showToast(errorMessage(err, "Couldn't cancel the bill"), 'error');
    } finally {
      setCancelling(false);
    }
  };

  const active = bill?.status === 'ACTIVE';
  const returned = Number(bill?.returnedAmount ?? 0);
  // Edit, for those who may, while the bill is active and nothing came back.
  const editable = !!bill && canEdit && active && !(returned > 0);
  // ⋯ More: Send WhatsApp link (see linkToo), then Return items, Cancel bill and Delete bill, each for those who may.
  const more: MenuAction[] = [];
  if (bill && linkToo) {
    more.push({ key: 'link', label: 'Send WhatsApp link', icon: <Link2 size={15} />, onSelect: handleLink });
  }
  if (bill && canManage && hasReturnableItems(bill)) {
    more.push({ key: 'return', label: 'Return items', icon: <Undo2 size={15} />, onSelect: () => setReturnOpen(true) });
  }
  if (canManage && active) {
    more.push({ key: 'cancel', label: 'Cancel bill', icon: <Ban size={15} />, danger: true, onSelect: () => setConfirmCancel(true) });
  }
  if (bill && canDelete) {
    more.push({ key: 'delete', label: 'Delete bill', icon: <Trash2 size={15} />, danger: true, onSelect: () => setConfirmDelete(true) });
  }

  return (
    <>
      <div className="fixed inset-0 z-50">
        <div className="absolute inset-0 bg-black/40 backdrop-blur-sm" onClick={onClose} />
        <div
          role="dialog"
          aria-modal="true"
          aria-label={head ? `Bill ${head.billNumber}` : 'Bill'}
          className="absolute right-0 top-0 h-full w-full sm:max-w-[440px] bg-surface flex flex-col animate-[slideIn_0.25s_ease-out]"
        >
          {/* Top bar: the way back (opened from another page), the title and Close */}
          <div className="bg-white px-4 sm:px-6 py-4 flex items-center justify-between gap-3 shadow-[0_1px_16px_rgba(25,28,30,0.04)]">
            <div className="min-w-0">
              {from && (
                <button
                  type="button"
                  onClick={onBack}
                  className="flex items-center gap-1.5 max-w-full mb-1 text-xs font-semibold text-outline hover:text-on-surface transition-colors"
                >
                  <ArrowLeft size={14} className="shrink-0" />
                  <span className="truncate">Back to {from}</span>
                </button>
              )}
              <h3 className="truncate text-lg font-extrabold text-on-surface tracking-tight">Bill details</h3>
            </div>
            <button type="button" onClick={onClose} aria-label="Close" className="shrink-0 text-outline hover:text-on-surface transition-colors">
              <X size={20} />
            </button>
          </div>

          <div className="flex-1 overflow-y-auto px-5 py-5 space-y-3">
            {!head ? (
              read === null ? (
                <EmptyNote icon={<Receipt size={28} />} text="Couldn't open this bill. It may have been deleted." />
              ) : (
                <>
                  <ItemsSkeleton />
                  <div className={`${cardClass} px-5 py-4 flex items-start justify-between gap-3`}>
                    <div>
                      <div className="sk h-3 w-52" />
                      <div className="sk h-3 w-36 mt-2" />
                    </div>
                    <div className="sk h-4 w-14" />
                  </div>
                </>
              )
            ) : (
              <>
                {/* The bill itself, once it's read: the firm's band (edge to edge), the due, the items and totals */}
                {!bill ? (
                  read === null ? (
                    <EmptyNote icon={<Receipt size={28} />} text="Couldn't open this bill. It may have been deleted." />
                  ) : (
                    <ItemsSkeleton />
                  )
                ) : (
                  <BillCard bill={bill} className="-mx-5 -mt-5" />
                )}

                {/* Only the bill (owner, 19 Nov 2026): its delivery, returns and WhatsApp status are in the bill's
                    History panel and on Loading & Delivery, not here. */}
              </>
            )}
          </div>

          {/* One row on the right: Edit (when allowed), Print · WhatsApp · PDF as icons, and ⋯ More for
              the rest. */}
          {bill && (
            <div className="px-5 sm:px-6 py-4 bg-white border-t border-outline-variant/40 flex items-center justify-end gap-2" data-testid="bill-actions">
              {editable && (
                <button
                  type="button"
                  onClick={() => navigate('/billing', { state: { editBillId: bill.id } })}
                  className={`${primaryBtn} h-10 shrink-0`}
                >
                  <Pencil size={14} /> Edit
                </button>
              )}
              <div className="flex items-center gap-1.5">
                <button
                  type="button"
                  onClick={() => setPrintOpen(true)}
                  aria-label="Print"
                  data-tooltip="Print"
                  className={squareBtn}
                >
                  <Printer size={16} />
                </button>
                <button
                  type="button"
                  onClick={handleWhatsApp}
                  disabled={sharing}
                  aria-label="Share on WhatsApp"
                  data-tooltip="Share on WhatsApp"
                  className={squareBtn}
                  style={sharing ? { opacity: 0.5, cursor: 'not-allowed' } : undefined}
                >
                  <Send size={16} />
                </button>
                <button
                  type="button"
                  onClick={handlePdf}
                  aria-label="Download PDF"
                  data-tooltip="Download PDF"
                  className={squareBtn}
                >
                  <FileDown size={16} />
                </button>
              </div>
              {more.length > 0 && <MoreMenu actions={more} />}
            </div>
          )}
        </div>
      </div>

      {bill && (
        <>
          <ConfirmDialog
            open={confirmCancel}
            busy={cancelling}
            icon={Ban}
            title="Cancel this bill?"
            message={
              <>
                Bill <span className="font-semibold text-on-surface">{bill.billNumber}</span> will be cancelled
                and its stock restored.
                {/* What the customer paid on it stays theirs, as on a delete (1 Nov 2026); a walk-in's stays on it. */}
                {(bill.paidAmount ?? 0) > 0 && bill.customerId != null && (
                  <> The <span className="font-semibold text-on-surface">{money(bill.paidAmount)}</span> paid on it stays
                  with {bill.customerName}: it pays their other dues, oldest first, and anything left is kept as their advance.</>
                )}{' '}This action cannot be undone.
              </>
            }
            confirmLabel="Cancel Bill"
            busyLabel="Cancelling…"
            cancelLabel="Keep Bill"
            onConfirm={handleCancel}
            onCancel={() => setConfirmCancel(false)}
          />
          {confirmDelete && (
            <DeleteBillDialog
              bill={bill}
              onCancel={() => setConfirmDelete(false)}
              onDeleted={(deleted) => { setConfirmDelete(false); onDeleted(deleted); }}
            />
          )}
          {printOpen && <PrintBillDialog bill={bill} onClose={() => setPrintOpen(false)} />}
          {returnOpen && (
            <ReturnItemsDialog
              bill={bill}
              onClose={() => setReturnOpen(false)}
              onDone={(updated) => {
                setReturnOpen(false);
                changed(updated);
              }}
            />
          )}
        </>
      )}
    </>
  );
}

/** The line items' card while the bill is read. */
function ItemsSkeleton() {
  return (
    <div className={`${cardClass} overflow-hidden`}>
      <div className="px-5 py-3.5"><div className="sk h-4 w-28" /></div>
      {[0, 1, 2].map((i) => (
        <div key={i} className="px-5 py-3 border-t border-surface-container-low flex items-start justify-between gap-3">
          <div>
            <div className="sk h-4 w-40" />
            <div className="sk h-3 w-24 mt-1.5" />
          </div>
          <div className="sk h-4 w-20" />
        </div>
      ))}
    </div>
  );
}

/** One of ⋯ More's choices. */
interface MenuAction {
  key: string;
  label: string;
  icon: ReactNode;
  /** Cancel and Delete: in red. */
  danger?: boolean;
  onSelect: () => void;
}

/**
 * ⋯ More, at the footer's right: a small menu that opens above it (the footer is at the bottom of
 * the screen), looking like the app's other dropdowns (SelectMenu). It's drawn on the page's body
 * with fixed positioning, so the panel can't clip it. It closes on a click outside, Escape, a
 * scroll or resize, or once a choice is made. ↑/↓ move between the choices.
 */
function MoreMenu({ actions }: { actions: MenuAction[] }) {
  // Where the menu sits (from the viewport's right and bottom edges): null while it's closed.
  const [at, setAt] = useState<{ right: number; bottom: number } | null>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const open = at !== null;

  const toggle = () => {
    if (open) { setAt(null); return; }
    const rect = triggerRef.current?.getBoundingClientRect();
    if (!rect) return;
    setAt({ right: window.innerWidth - rect.right, bottom: window.innerHeight - rect.top + 6 });
  };

  useEffect(() => {
    if (!open) return;
    // The first choice gets the focus, so the keyboard can carry on from the button.
    menuRef.current?.querySelector<HTMLButtonElement>('[role="menuitem"]')?.focus();
    const onDown = (e: MouseEvent) => {
      const t = e.target as Node;
      if (triggerRef.current?.contains(t) || menuRef.current?.contains(t)) return;
      setAt(null);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      setAt(null);
      triggerRef.current?.focus();
    };
    const close = () => setAt(null);
    document.addEventListener('mousedown', onDown);
    document.addEventListener('keydown', onKey);
    window.addEventListener('resize', close);
    // Capture phase: scrolling the panel (or anything else) closes it too.
    window.addEventListener('scroll', close, true);
    return () => {
      document.removeEventListener('mousedown', onDown);
      document.removeEventListener('keydown', onKey);
      window.removeEventListener('resize', close);
      window.removeEventListener('scroll', close, true);
    };
  }, [open]);

  const onMenuKey = (e: React.KeyboardEvent) => {
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
    e.preventDefault();
    const items = [...(menuRef.current?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]') ?? [])];
    const i = items.indexOf(document.activeElement as HTMLButtonElement);
    const next = e.key === 'ArrowDown' ? (i + 1) % items.length : (i - 1 + items.length) % items.length;
    items[next]?.focus();
  };

  return (
    <>
      <button
        ref={triggerRef}
        type="button"
        onClick={toggle}
        aria-label="More actions"
        aria-haspopup="menu"
        aria-expanded={open}
        // The label isn't shown over the open menu; it opens leftwards (the panel's edge is the screen's).
        data-tooltip={open ? undefined : 'More'}
        data-tooltip-align="end"
        className={squareBtn}
      >
        <MoreHorizontal size={18} />
      </button>
      {at && createPortal(
        <div
          ref={menuRef}
          role="menu"
          aria-label="More actions"
          onKeyDown={onMenuKey}
          style={{ position: 'fixed', right: at.right, bottom: at.bottom, zIndex: 60 }}
          className="min-w-[180px] w-max py-1 overflow-hidden rounded-xl bg-white border border-outline-variant/40 shadow-[0_12px_32px_rgba(25,28,30,0.16)] animate-[fadeIn_0.12s_ease-out]"
        >
          {actions.map((a) => (
            <button
              key={a.key}
              type="button"
              role="menuitem"
              onClick={() => { setAt(null); a.onSelect(); }}
              className={`w-full flex items-center gap-2.5 px-3 py-2.5 text-sm text-left transition-colors outline-none ${
                a.danger
                  ? 'text-red-600 hover:bg-red-50 focus-visible:bg-red-50'
                  : 'text-on-surface hover:bg-surface-container-low focus-visible:bg-surface-container-low'
              }`}
            >
              <span className="w-4 shrink-0 flex items-center justify-center">{a.icon}</span>
              <span className="whitespace-nowrap">{a.label}</span>
            </button>
          ))}
        </div>,
        document.body,
      )}
    </>
  );
}

/** What the delete dialog needs of a bill: a list row has it. */
type DeletableBill = Pick<Bill, 'id' | 'billNumber' | 'status' | 'paidAmount' | 'customerId' | 'customerName'>;

/**
 * "Delete this bill?" with the reason, kept with the deleted bill (Deleted Bills). The reason must
 * be filled (30 Oct 2026, the owner: "a mandatory box which must be filled"): Delete Bill stays off
 * until it has at least 3 characters (the server refuses less, and more than 300). Used by the
 * bill's panel and the Bills list's Delete icon (from its row). Mount it per bill (a fresh reason box).
 */
export function DeleteBillDialog({ bill, onCancel, onDeleted }: {
  bill: DeletableBill;
  onCancel: () => void;
  onDeleted: (bill: DeletableBill) => void;
}) {
  const { showToast } = useToast();
  const [reason, setReason] = useState('');
  const [deleting, setDeleting] = useState(false);
  const length = [...reason.trim()].length;
  const reasonOk = length >= DELETE_REASON_MIN;

  const handleDelete = async () => {
    if (!reasonOk) return;
    setDeleting(true);
    try {
      await billApi.delete(bill.id, reason);
      showToast(`Bill ${bill.billNumber} deleted`, 'success');
      onDeleted(bill);
    } catch (err) {
      showToast(errorMessage(err, "Couldn't delete the bill"), 'error');
      setDeleting(false);
      onCancel();
    }
  };

  return (
    <ConfirmDialog
      open
      busy={deleting}
      title="Delete this bill?"
      message={
        <>
          Bill <span className="font-semibold text-on-surface">{bill.billNumber}</span> will be permanently
          deleted.{bill.status === 'ACTIVE' && ' Its items go back into stock and any due is removed from the customer.'}
          {/* What the customer paid on it stays theirs, as a lump sum (1 Nov 2026); a walk-in's goes with the bill. */}
          {(bill.paidAmount ?? 0) > 0 && (bill.customerId != null ? (
            <> The <span className="font-semibold text-on-surface">{money(bill.paidAmount)}</span> paid on it stays
            with {bill.customerName}: it pays their other dues, oldest first, and anything left is kept as their advance.</>
          ) : (
            <> Payments of <span className="font-semibold text-on-surface">{money(bill.paidAmount)}</span> recorded
            on it are removed too — refund the customer if needed.</>
          ))}{' '}This cannot be undone.
          <label htmlFor={`delete-reason-${bill.id}`} className="block mt-3 text-xs font-semibold text-on-surface">
            Reason for deleting <span className="text-red-600" aria-hidden="true">*</span>
          </label>
          <input
            id={`delete-reason-${bill.id}`}
            type="text"
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            maxLength={DELETE_REASON_MAX}
            required
            aria-required="true"
            aria-describedby={`delete-reason-hint-${bill.id}`}
            placeholder="Why is this bill being deleted?"
            className="block w-full mt-1 px-3 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface placeholder:text-outline outline-none focus:ring-2 focus:ring-primary/20"
          />
          <span id={`delete-reason-hint-${bill.id}`} className={`block mt-1 text-xs ${length > 0 && !reasonOk ? 'text-red-600' : 'text-outline'}`}>
            {length > 0 && !reasonOk ? `At least ${DELETE_REASON_MIN} characters.` : 'Required. Kept with the deleted bill.'}
          </span>
        </>
      }
      confirmLabel="Delete Bill"
      busyLabel="Deleting…"
      cancelLabel="Keep Bill"
      confirmDisabled={!reasonOk}
      onConfirm={handleDelete}
      onCancel={onCancel}
    />
  );
}
