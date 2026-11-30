/**
 * Customers-page payments, the same rules as the server (CustomerService.recordPayment):
 * - Lump sum: clears the customer's bills and opening dues oldest first (an opening due with no
 *   date is the oldest); each one it covers is cleared, the next is part-paid, and nothing goes
 *   further except onto an old balance no bill or opening due carries.
 * - Bill by bill: pays the one picked; with none picked, the one whose due is exactly the amount
 *   (the oldest of several). An amount that matches none isn't guessed: pick one, or use lump sum.
 * - The date: bill by bill, a payment for an earlier day can't pay a bill or opening due dated
 *   after it. A lump sum always can (30 Oct 2026, the owner: "it would first clear the old dues; if
 *   some amount is left, then clear it from newer dues"): the preview says what goes on ones dated
 *   after its day, and the payment keeps the day picked.
 * Used to preview a payment in the Record Payment dialog before it's saved.
 */
import type { CustomerPayment, PaidTo } from '../types';
import type { OpenDue } from '../services/customerApi';
import { parseIsoDate } from './dateRange';

export type Allocation = 'LUMP_SUM' | 'BILL_BY_BILL';

export interface PaymentChoice {
  allocation: Allocation;
  /** Bill by bill: the bill or opening due picked (null: match the amount). */
  pick: { kind: OpenDue['kind']; id: number } | null;
}

export interface PlanLine {
  item: OpenDue;
  /** What this payment puts on it (0: not reached). */
  part: number;
  /** What's still due on it after. */
  left: number;
}

export interface PaymentPlan {
  /** Lump sum: every open bill and opening due in order; bill by bill: the one it pays. */
  lines: PlanLine[];
  /** Lump sum: what goes onto the old balance no bill or opening due carries. */
  balance: number;
  /** Bill by bill with no pick: how many have exactly the amount due (the oldest is paid). */
  sameDue: number;
  /**
   * Lump sum for an earlier day (`day`, yyyy-mm-dd) that also reaches bills or opening dues dated
   * after it: those `lines`, and what it puts on them. Null when it reaches none.
   */
  afterDay: { day: string; lines: PlanLine[]; amount: number } | null;
  /** Why it can't be recorded as chosen; null when it can. */
  problem: string | null;
}

const paise = (n: number) => Math.round(n * 100);

export const rs = (n: number) => `Rs ${n.toLocaleString('en-IN', { maximumFractionDigits: 2 })}`;

/** "02 Sep" this year, "02 Sep 2025" before; '' for none. */
export function shortDay(iso: string | null): string {
  if (!iso) return '';
  const [y, m, d] = iso.split('-').map(Number);
  const date = new Date(y, m - 1, d);
  return date.toLocaleDateString('en-IN', {
    day: '2-digit', month: 'short', ...(y !== new Date().getFullYear() ? { year: 'numeric' } : {}),
  });
}

/**
 * "Bill 27-10-26-0003", "Opening due OD-02-09-26-0001" (or "Opening due 112" from before 28 Oct
 * 2026), "Opening due of 02 Sep" or "Opening due (no number)".
 */
export function dueLabel(item: { kind: string; reference: string | null; date: string | null }): string {
  if (item.kind === 'BILL') return `Bill ${item.reference}`;
  if (item.reference) return `Opening due ${item.reference}`;
  if (item.date) return `Opening due of ${shortDay(item.date)}`;
  return 'Opening due (no number)';
}

/**
 * The plan for a payment dated `paidOn` (yyyy-mm-dd). Bill by bill: a problem when the one it pays
 * is dated after that day. Lump sum: never refused for it; `afterDay` names what it puts on newer ones.
 */
export function planPayment(open: OpenDue[], totalDue: number, amount: number, choice: PaymentChoice, paidOn?: string): PaymentPlan {
  const plan = planAmount(open, totalDue, amount, choice);
  const late = paidOn && !plan.problem ? plan.lines.filter((l) => l.part > 0 && l.item.date && l.item.date > paidOn) : [];
  if (!paidOn || late.length === 0) return plan;
  if (choice.allocation === 'LUMP_SUM') {
    return { ...plan, afterDay: { day: paidOn, lines: late, amount: late.reduce((sum, l) => sum + paise(l.part), 0) / 100 } };
  }
  return { ...plan, problem: `The payment date can't be before the bill's date (${shortDay(late[0].item.date)}).` };
}

function planAmount(open: OpenDue[], totalDue: number, amount: number, choice: PaymentChoice): PaymentPlan {
  const plan: PaymentPlan = { lines: [], balance: 0, sameDue: 0, afterDay: null, problem: null };
  if (!(amount > 0)) return { ...plan, problem: 'Enter the amount' };
  if (paise(amount) > paise(totalDue)) return { ...plan, problem: `More than the total due of ${rs(totalDue)}` };

  if (choice.allocation === 'LUMP_SUM') {
    let left = paise(amount);
    for (const item of open) {
      const part = Math.min(left, paise(item.due));
      plan.lines.push({ item, part: part / 100, left: (paise(item.due) - part) / 100 });
      left -= part;
    }
    plan.balance = left / 100;
    return plan;
  }

  let target: OpenDue | undefined;
  if (choice.pick) {
    target = open.find((i) => i.kind === choice.pick!.kind && i.id === choice.pick!.id);
    if (!target) return { ...plan, problem: 'Pick a bill or opening due' };
    if (paise(amount) > paise(target.due)) {
      return { ...plan, problem: `${rs(amount)} is more than the ${rs(target.due)} due on it` };
    }
  } else {
    const same = open.filter((i) => paise(i.due) === paise(amount));
    plan.sameDue = same.length;
    target = same[0];
    if (!target) {
      return { ...plan, problem: `No bill or opening due has exactly ${rs(amount)} due. Pick one below, or use Lump sum.` };
    }
  }
  plan.lines = [{ item: target, part: amount, left: (paise(target.due) - paise(amount)) / 100 }];
  return plan;
}

/**
 * What a payment paid, in a line: "Cleared opening due 112, Rs 4,000 on opening due 140", and what
 * it still keeps as advance ("Rs 1,000 kept as advance").
 * With `dates`, each one's date follows it ("Cleared bill 26-10-05-0007 (05 Oct)").
 */
export function describePaidTo(p: Pick<CustomerPayment, 'paidTo'>, { dates = false } = {}): string {
  const paid = p.paidTo ?? [];
  const name = (x: PaidTo) => lower(dueLabel(x)) + (dates && x.date && (x.kind === 'BILL' || x.reference) ? ` (${shortDay(x.date)})` : '');
  const onDues = paid.filter((x) => x.kind === 'BILL' || x.kind === 'OPENING_DUE');
  const cleared = onDues.filter((x) => x.cleared);
  const parts: string[] = [];
  if (cleared.length > 3) {
    const bills = cleared.filter((x) => x.kind === 'BILL').length;
    const dues = cleared.length - bills;
    parts.push(`Cleared ${[bills ? `${bills} bill${bills === 1 ? '' : 's'}` : '', dues ? `${dues} opening due${dues === 1 ? '' : 's'}` : '']
      .filter(Boolean).join(' and ')}`);
  } else if (cleared.length) {
    parts.push(`Cleared ${cleared.map(name).join(', ')}`);
  }
  for (const x of onDues.filter((y) => !y.cleared)) parts.push(`${rs(x.amount)} on ${name(x)}`);
  const balance = paid.find((x) => x.kind === 'BALANCE');
  if (balance) parts.push(`${rs(balance.amount)} on the older balance`);
  const advance = paid.find((x) => x.kind === 'ADVANCE');
  if (advance) parts.push(`${rs(advance.amount)} kept as advance`);
  return parts.join(', ');
}

/** " against 3 bills" (or " against 2 bills and 1 opening due"): what a payment went onto, counted for the saved toast; '' for none. */
export function againstNote(p: Pick<CustomerPayment, 'paidTo'>): string {
  const paid = p.paidTo ?? [];
  const bills = paid.filter((x) => x.kind === 'BILL').length;
  const dues = paid.filter((x) => x.kind === 'OPENING_DUE').length;
  const parts = [bills ? `${bills} bill${bills === 1 ? '' : 's'}` : '', dues ? `${dues} opening due${dues === 1 ? '' : 's'}` : ''];
  return bills || dues ? ` against ${parts.filter(Boolean).join(' and ')}` : '';
}

/** "Bill 12" → "bill 12", for the middle of a sentence. */
export const lower = (label: string) => label.charAt(0).toLowerCase() + label.slice(1);

// ── The payment date (Record Payment on the Customers and Suppliers pages) ──────────────────

/** No payment is dated before this (the server refuses it too). */
export const EARLIEST_PAYMENT_DAY = '2000-01-01';

/**
 * Today as yyyy-mm-dd in India, the day the server checks payments against, whatever time
 * zone this device is set to.
 */
export const todayIso = () => {
  const part = Object.fromEntries(new Intl.DateTimeFormat('en-GB', {
    timeZone: 'Asia/Kolkata', year: 'numeric', month: '2-digit', day: '2-digit',
  }).formatToParts(new Date()).map((p) => [p.type, p.value]));
  return `${part.year}-${part.month}-${part.day}`;
};

/** Why a payment can't be dated `day` (yyyy-mm-dd), or null when it can: today or earlier. */
export function paymentDateProblem(day: string): string | null {
  if (!day) return 'Pick the day it was paid.';
  if (day > todayIso()) return "The date can't be later than today.";
  if (day < EARLIEST_PAYMENT_DAY) return "The date can't be before 2000.";
  return null;
}

/** " for 26 Oct 2026" when the payment is for an earlier day, '' for today (for the saved toast). */
export const paidOnNote = (day: string) => (day === todayIso() ? ''
  : ` for ${parseIsoDate(day).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric' })}`);

export type { PaidTo };
