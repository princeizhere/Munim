import { useState } from 'react';
import { X } from 'lucide-react';
import { customerApi, type OpeningDue } from '../services/customerApi';
import type { Customer } from '../types';
import { useToast } from '../context/ToastContext';
import { todayIso } from '../lib/payments';
import { errorMessage, formatRs, savePrintLook } from './OrderShared';

/** The server's limits (OpeningDueService): not before 1990, not after today, up to Rs 10 crore. */
const EARLIEST_DUE_DAY = '1990-01-01';
const MAX_AMOUNT = 100_000_000;

const fieldClass = 'w-full min-w-0 mt-1 px-4 py-2.5 bg-surface-container-low rounded-xl text-sm text-on-surface outline-none focus:ring-2 focus:ring-primary/20';
const labelClass = 'text-xs font-semibold text-outline uppercase tracking-wider';

/**
 * Add Due on the Customers page (owner, 25 Nov 2026): one due the customer owed from before Munim,
 * typed in: its amount, date (today unless changed; cleared, it has none and counts as the oldest) and
 * the bill or khata number written on the paper, if any. Saved as an opening due, so it shows in
 * Bill History (edited or deleted there) and Record Payment can pay it. The same window as Record
 * Payment's.
 */
export default function AddDueDialog({ customer, onClose, onAdded }: {
  customer: Customer;
  onClose: () => void;
  /** The opening due saved; the customer's due went up by its amount. */
  onAdded: (due: OpeningDue) => void;
}) {
  const [amount, setAmount] = useState('');
  const [date, setDate] = useState(todayIso);
  const [ref, setRef] = useState('');
  const [saving, setSaving] = useState(false);
  const { showToast } = useToast();

  const value = Number(amount);
  const amountProblem = amount === '' ? null
    : !(value > 0) ? 'The amount must be more than 0.'
      : value > MAX_AMOUNT ? 'More than Rs 10 crore: check the amount.' : null;
  const dateProblem = date && date > todayIso() ? "The date can't be later than today."
    : date && date < EARLIEST_DUE_DAY ? "The date can't be before 1990." : null;
  const blocked = amount === '' || amountProblem != null || dateProblem != null || saving;
  const after = customer.totalDue + (value > 0 ? value : 0);

  // Not closed while saving: a new window would send it again.
  const close = () => { if (!saving) onClose(); };

  const save = async () => {
    if (blocked) return;
    setSaving(true);
    try {
      const res = await customerApi.addOpeningDue(customer.id, {
        amount: value,
        billDate: date || null,
        writtenRef: ref.trim() || null,
      });
      showToast(`${formatRs(res.data.amount)} due added for ${customer.name}${res.data.reference ? ` (${res.data.reference})` : ''}`, 'success');
      onAdded(res.data);
    } catch (err) {
      showToast(errorMessage(err, "Couldn't add the due"), 'error');
      setSaving(false);
    }
  };

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-labelledby="add-due-title"
      onMouseDown={close}
      onKeyDown={(e) => { if (e.key === 'Escape') close(); }}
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
        className="bg-white w-full max-w-lg my-auto max-h-[calc(100vh-2rem)] overflow-y-auto"
        style={{
          borderRadius: 'var(--r-xl)',
          boxShadow: '0 24px 64px -16px rgba(41, 38, 27, 0.30), 0 0 0 1px var(--line)',
          padding: 20,
        }}
      >
        <div className="flex items-center justify-between mb-5">
          <h3 id="add-due-title" className="text-lg font-bold text-on-surface m-0">Add Due</h3>
          <button onClick={close} disabled={saving} aria-label="Close" className="text-outline hover:text-on-surface">
            <X size={20} />
          </button>
        </div>
        <div className="mb-4">
          <div className="text-sm font-semibold text-on-surface">{customer.name}</div>
          <div className="text-xs text-outline">
            {customer.totalDue < 0
              ? `Nothing due: ${formatRs(-customer.totalDue)} advance`
              : customer.totalDue === 0 ? 'Nothing due now' : `Due now: ${formatRs(customer.totalDue)}`}
          </div>
        </div>
        <form
          className="space-y-4"
          onSubmit={(e) => { e.preventDefault(); void save(); }}
        >
          {/* Amount and the date side by side; stacked on a phone. */}
          <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 items-start">
            <div className="min-w-0">
              <label htmlFor="add-due-amount" className={labelClass}>Amount</label>
              <input
                id="add-due-amount"
                type="number"
                inputMode="decimal"
                min="0"
                step="0.01"
                value={amount}
                onChange={(e) => setAmount(e.target.value)}
                placeholder="Enter amount"
                autoFocus
                aria-invalid={amountProblem != null}
                aria-describedby={amountProblem ? 'add-due-amount-problem' : undefined}
                className={`${fieldClass} ${amountProblem ? 'ring-2 ring-red-300' : ''}`}
              />
              {amountProblem && <div id="add-due-amount-problem" className="text-xs text-red-600 mt-1">{amountProblem}</div>}
            </div>
            <div className="min-w-0">
              <label htmlFor="add-due-date" className={labelClass}>Date</label>
              <input
                id="add-due-date"
                type="date"
                min={EARLIEST_DUE_DAY}
                max={todayIso()}
                value={date}
                onChange={(e) => setDate(e.target.value)}
                aria-invalid={dateProblem != null}
                aria-describedby={dateProblem ? 'add-due-date-problem' : undefined}
                className={`${fieldClass} ${dateProblem ? 'ring-2 ring-red-300' : ''}`}
              />
              {dateProblem
                ? <div id="add-due-date-problem" className="text-xs text-red-600 mt-1">{dateProblem}</div>
                : !date && <div className="text-xs text-outline mt-1">No date: counts as the oldest due.</div>}
            </div>
          </div>
          <div>
            <label htmlFor="add-due-ref" className={labelClass}>
              Bill / khata no. <span className="normal-case tracking-normal font-medium">(optional)</span>
            </label>
            <input
              id="add-due-ref"
              value={ref}
              maxLength={60}
              onChange={(e) => setRef(e.target.value)}
              placeholder="As written on the paper, e.g. 1187"
              className={fieldClass}
            />
          </div>
          <div
            data-testid="add-due-preview"
            className="text-[13px] text-on-surface-variant rounded-xl px-3.5 py-3"
            style={{ background: 'var(--surface-2)', border: '1px solid var(--line)' }}
          >
            {value > 0 && !amountProblem ? (
              <>
                Due goes from <b className="text-on-surface">{formatRs(customer.totalDue)}</b> to{' '}
                <b className="text-on-surface">{formatRs(after)}</b>.
                {customer.totalDue < 0 && ' Their advance pays it first.'}
              </>
            ) : 'Type the amount the customer owes from before Munim.'}
          </div>
          <div className="flex gap-3 pt-2">
            <button
              type="button"
              onClick={close}
              disabled={saving}
              style={{ ...savePrintLook, flex: 1, justifyContent: 'center', padding: '12px 16px', borderColor: '#c9c4b1', color: '#56523f' }}
            >
              Cancel
            </button>
            <button
              type="submit"
              disabled={blocked}
              style={{
                ...savePrintLook,
                flex: 1,
                justifyContent: 'center',
                padding: '12px 16px',
                opacity: blocked ? 0.55 : 1,
                cursor: blocked ? 'not-allowed' : 'pointer',
              }}
            >
              {saving ? 'Saving…' : 'Add Due'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
