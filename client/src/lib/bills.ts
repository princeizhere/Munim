import type { Bill } from '../types';

/**
 * Where a bill opens: the Bills page with the bill in its side panel. Every link to a bill
 * uses this. There's no bill page of its own (removed 29 Oct 2026); an old `/bills/<id>`
 * address redirects here.
 */
export const billPath = (id: number) => `/bills?bill=${id}`;

/**
 * Sent with a link to a bill from another page (`navigate(billPath(id), { state })`): the
 * panel then offers "Back to <from>", which is the browser's Back.
 */
export type BillLinkState = { from: string };

/**
 * The MRP after a product's name, so two products of one name tell apart ("5 Star 5/-",
 * "5 Star 10/-"): whole rupees without paise, else with them ("12.50/-").
 */
export const mrpTag = (mrp: number) => {
  const r = Math.round(mrp * 100) / 100;
  const paise = Number.isInteger(r) ? 0 : 2;
  return `${r.toLocaleString('en-IN', { minimumFractionDigits: paise, maximumFractionDigits: paise })}/-`;
};

/** How a bill stands, as the Bills list and the bill's panel show it. */
export type BillStatus = 'PAID' | 'PARTIAL' | 'UNPAID' | 'CANCELLED';

/** A cancelled bill is neither paid nor owed, whatever its amounts say. */
export const billStatus = (b: Pick<Bill, 'status' | 'dueAmount' | 'paidAmount'>): BillStatus =>
  b.status === 'CANCELLED' ? 'CANCELLED'
    : (b.dueAmount ?? 0) <= 0 ? 'PAID' : (b.paidAmount ?? 0) > 0 ? 'PARTIAL' : 'UNPAID';

const MODE_LABEL: Record<string, string> = { CASH: 'Cash', UPI: 'UPI', CARD: 'Card' };

/** The one mode every payment on the bill used ("Cash", "UPI", "Card"); null with none or with several. */
export function paidMode(bill: Pick<Bill, 'payments'>): string | null {
  const modes = Array.from(new Set((bill.payments ?? []).map((p) => p.paymentMode)));
  return modes.length === 1 ? MODE_LABEL[modes[0]] ?? modes[0] : null;
}

/** On a printed bill: "Paid (Cash)" when every payment used one mode, else just "Paid". */
export function paidLabel(bill: Pick<Bill, 'payments'>) {
  const mode = paidMode(bill);
  return mode ? `Paid (${mode})` : 'Paid';
}

export const BILL_STATUS_STYLES: Record<BillStatus, string> = {
  PAID: 'bg-green-500',
  PARTIAL: 'bg-sky-500',
  UNPAID: 'bg-amber-500',
  CANCELLED: 'bg-red-500',
};
