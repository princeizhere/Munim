import type { ActivityChange, ActivityEntry } from '../services/activityApi';
import HistoryList from './HistoryList';

/**
 * Everything done to one bill, oldest first, the way an order card says who took it: who made
 * the bill, took each payment, edited it (with what changed), took goods back, shared it or
 * cancelled it, and when. Shown on the bill itself to everyone who can see the bill, and on a
 * deleted bill (Deleted Bills), ending with who deleted it and why.
 */

/** "created a bill" → "made the bill", "took a payment on a bill" → "took a payment". */
const onThisBill = (e: ActivityEntry) =>
  e.label
    .replace('created a bill', 'made the bill')
    .replace(' on a bill', '')
    .replace(' a bill', ' the bill');

/** The part of the summary worth repeating here (the bill's own number and total are on the page). */
function detail(e: ActivityEntry): string | null {
  const parts = e.summary?.split(' · ') ?? [];
  const first = parts[0] ?? null;
  // A payment for an earlier day keeps its day: "₹500 Cash · paid on 26 Oct 2026".
  if (e.action === 'BILL_PAYMENT') return parts[1]?.startsWith('paid on ') ? parts.slice(0, 2).join(' · ') : first;
  if (e.action === 'BILL_RETURN') return first;
  // Loading & Delivery: just "loaded goods for delivery" / "marked goods delivered", not what was
  // loaded or delivered; that list can run to every line on the bill.
  if (e.action === 'BILL_LOADED' || e.action === 'BILL_UNLOADED' || e.action === 'BILL_DELIVERED') return null;
  if (e.action === 'BILL_SHARED') return e.summary?.match(/to (\d+)$/)?.[0] ?? null;
  // From the firm's own number: "to +91 98765 43210 · the PDF in their chat", or why it failed.
  // It follows the bill's line: number, customer and total, or just "Bill #12" for a bill not found.
  if (e.action === 'BILL_WHATSAPP_SENT' || e.action === 'BILL_WHATSAPP_FAILED') {
    return parts.slice(first?.startsWith('Bill #') ? 1 : 3).join(' · ') || null;
  }
  // Why it was deleted, when they said.
  if (e.action === 'BILL_DELETED') return e.changes.find((c) => c.field === 'Reason')?.from ?? null;
  return null;
}

/**
 * What changed, for an edit or a payment; a new bill's lines are already on the page. Also what a new
 * bill took from the customer's advance, and where a deleted or cancelled bill's payments went (its
 * customer's lump sum).
 */
const shownChanges = (e: ActivityEntry): ActivityChange[] => {
  if (e.action === 'BILL_EDITED' || e.action === 'BILL_PAYMENT') return e.changes.filter((c) => c.from !== null || c.to !== null);
  const only = (field: string) => e.changes.filter((c) => c.field === field && (c.to ?? c.from) !== null)
    .map((c) => ({ field, from: null, to: c.to ?? c.from }));
  if (e.action === 'BILL_CREATED') return only('From advance');
  if (e.action === 'BILL_DELETED' || e.action === 'BILL_CANCELLED') return only('Payment moved');
  return [];
};

const tone = (e: ActivityEntry) =>
  e.action === 'BILL_CANCELLED' || e.action === 'BILL_DELETED' || e.action === 'BILL_WHATSAPP_FAILED' ? 'bg-red-500'
    : e.action === 'BILL_PAYMENT' || e.action === 'BILL_DELIVERED' || e.action === 'BILL_WHATSAPP_SENT' ? 'bg-green-500'
      : e.action === 'BILL_LOADED' ? 'bg-sky-500' : e.action === 'BILL_UNLOADED' ? 'bg-amber-500' : 'bg-primary';

export default function BillHistory({ history }: { history: ActivityEntry[] }) {
  return <HistoryList history={history} label={onThisBill} detail={detail} changes={shownChanges} tone={tone} />;
}
