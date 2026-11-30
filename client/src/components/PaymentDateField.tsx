import { EARLIEST_PAYMENT_DAY, paymentDateProblem, todayIso } from '../lib/payments';

/**
 * Record Payment's Date, beside Amount (Customers and Suppliers pages): the day the money was
 * paid, today unless an earlier day is picked; a later day can't be picked. Sent as `paidOn`.
 * Same look as the Amount box next to it.
 */
export default function PaymentDateField({ id, value, onChange }: { id: string; value: string; onChange: (day: string) => void }) {
  const problem = paymentDateProblem(value);
  return (
    <div className="min-w-0">
      <label htmlFor={id} className="text-xs font-semibold text-outline uppercase tracking-wider">Date</label>
      <input
        id={id}
        type="date"
        min={EARLIEST_PAYMENT_DAY}
        max={todayIso()}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        className={`w-full min-w-0 mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20 ${problem ? 'ring-2 ring-red-300' : ''}`}
      />
      {problem && <div className="text-xs text-red-600 mt-1">{problem}</div>}
    </div>
  );
}
