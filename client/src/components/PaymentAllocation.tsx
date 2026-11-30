import { CircleAlert, Layers, ListChecks } from 'lucide-react';
import type { OpenDue } from '../services/customerApi';
import { rs, shortDay, type PaymentChoice, type PaymentPlan } from '../lib/payments';

/**
 * The Record Payment dialog's two ways to take a customer's payment (Customers page):
 * Lump sum (clears the oldest dues first, the default) or Bill by bill (pays the bill or opening
 * due picked, or the one whose due is exactly the amount). The rules are in lib/payments.ts.
 */
export function AllocationChoice({ value, onChange }: { value: PaymentChoice; onChange: (c: PaymentChoice) => void }) {
  const option = (allocation: PaymentChoice['allocation'], Icon: typeof Layers, title: string, sub: string) => {
    const active = value.allocation === allocation;
    return (
      <button
        type="button"
        aria-pressed={active}
        onClick={() => { if (!active) onChange({ allocation, pick: null }); }}
        className={`text-left rounded-xl px-3.5 py-3 border transition-colors ${
          active ? 'border-[#e9bfa8] bg-primary-container/25' : 'border-outline-variant/50 bg-white hover:bg-surface-container-low'
        }`}
      >
        <span className={`flex items-center gap-2 text-sm font-semibold ${active ? 'text-primary' : 'text-on-surface'}`}>
          <Icon size={15} />
          {title}
        </span>
        <span className="block text-xs text-on-surface-variant mt-0.5">{sub}</span>
      </button>
    );
  };
  return (
    <div>
      <label className="text-xs font-semibold text-outline uppercase tracking-wider">How is this payment paid?</label>
      <div className="grid grid-cols-2 gap-2 mt-1">
        {option('LUMP_SUM', Layers, 'Lump sum', 'Clears the oldest dues first')}
        {option('BILL_BY_BILL', ListChecks, 'Bill by bill', 'Pay the bill you pick')}
      </div>
    </div>
  );
}

interface PreviewProps {
  open: OpenDue[] | undefined;
  amount: number;
  plan: PaymentPlan;
  choice: PaymentChoice;
  onChange: (c: PaymentChoice) => void;
  /** Picking a bill fills in its due (the amount can still be changed). */
  onPickAmount: (due: number) => void;
}

/** Under the amount: bill by bill, the list to pick the bill from (the one picked, or the one the amount matches, marked). */
export function PaymentPreview({ open, amount, plan, choice, onChange, onPickAmount }: PreviewProps) {
  if (open === undefined) {
    return <div className="text-xs text-outline">Loading the unpaid bills…</div>;
  }
  return choice.allocation === 'LUMP_SUM'
    ? <LumpSumPreview amount={amount} plan={plan} />
    : <BillByBill open={open} amount={amount} plan={plan} choice={choice} onChange={onChange} onPickAmount={onPickAmount} />;
}

/**
 * Lump sum shows no bills (owner, 2 Nov 2026: which ones it clears isn't listed); only a problem
 * with the amount, e.g. more than the customer owes.
 */
function LumpSumPreview({ amount, plan }: { amount: number; plan: PaymentPlan }) {
  return amount > 0 && plan.problem ? <Problem text={plan.problem} /> : null;
}

function BillByBill({ open, amount, plan, choice, onChange, onPickAmount }: {
  open: OpenDue[]; amount: number; plan: PaymentPlan; choice: PaymentChoice;
  onChange: (c: PaymentChoice) => void; onPickAmount: (due: number) => void;
}) {
  const target = plan.problem ? null : plan.lines[0] ?? null;
  const chosen = choice.pick ?? (target ? { kind: target.item.kind, id: target.item.id } : null);
  return (
    <div className="space-y-2">
      {amount > 0 && plan.problem && <Problem text={plan.problem} />}
      {open.length === 0 ? (
        <div className="text-xs text-outline">No unpaid bills or opening dues.</div>
      ) : (
        <div role="radiogroup" aria-label="Unpaid bills and opening dues"
          className="rounded-xl border border-outline-variant/50 max-h-56 overflow-y-auto divide-y divide-outline-variant/30">
          {open.map((item) => {
            const on = chosen?.kind === item.kind && chosen.id === item.id;
            return (
              <button
                key={`${item.kind}-${item.id}`}
                type="button"
                role="radio"
                aria-checked={on}
                onClick={() => {
                  if (choice.pick && on) { onChange({ allocation: 'BILL_BY_BILL', pick: null }); return; }
                  onChange({ allocation: 'BILL_BY_BILL', pick: { kind: item.kind, id: item.id } });
                  onPickAmount(item.due);
                }}
                className={`w-full flex items-center gap-3 px-3.5 py-2.5 text-left text-sm ${on ? 'bg-primary-container/25' : 'bg-white hover:bg-surface-container-low'}`}
              >
                <span className={`w-4 h-4 rounded-full border-2 shrink-0 flex items-center justify-center ${on ? 'border-primary' : 'border-outline-variant'}`}>
                  {on && <span className="w-2 h-2 rounded-full bg-primary" />}
                </span>
                <span className={`text-[10px] font-bold uppercase tracking-wide px-1.5 py-0.5 rounded shrink-0 ${
                  item.kind === 'BILL' ? 'bg-surface-container-high text-on-surface-variant' : 'bg-amber-50 text-amber-800'
                }`}>
                  {item.kind === 'BILL' ? 'Bill' : 'Opening due'}
                </span>
                <span className="min-w-0 flex-1 truncate font-semibold text-on-surface">
                  {item.reference ?? 'No number'}
                  <span className="font-normal text-outline"> · {item.date ? shortDay(item.date) : 'no date'}</span>
                </span>
                <span className="shrink-0 font-semibold text-on-surface">{rs(item.due)}</span>
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}

function Problem({ text }: { text: string }) {
  return (
    <div className="rounded-xl bg-red-50 px-4 py-2.5 flex gap-2 text-sm text-red-700" role="alert">
      <CircleAlert size={16} className="shrink-0 mt-0.5" />
      <span>{text}</span>
    </div>
  );
}
